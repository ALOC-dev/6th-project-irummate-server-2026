package com.irummate.domain.user.service;

import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.domain.user.entity.UserDetails;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.PhoneVerificationRepository;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = PhoneVerificationPersistenceTest.PersistenceConfiguration.class, properties = {
        "spring.config.import=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.sql.init.mode=never",
        "spring.main.web-application-type=none",
        "PHONE_VERIFICATION_REQUIRED=true"
})
class PhoneVerificationPersistenceTest {
    @Autowired private PhoneVerificationService service;
    @Autowired private PhoneVerificationRepository attempts;
    @Autowired private UserDetailsRepository userDetails;
    @Autowired private UsersRepository users;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoBean private PrivacyConsentService consents;
    @MockitoBean private OctomoClient octomo;

    @Test
    void confirmedProofSurvivesRollbackAndIsDeletedOnCommit() {
        when(octomo.hasMessage(anyString(), anyString())).thenReturn(true);
        long userId = createUser();

        String phoneNumber = "010-1234-5678";
        var challenge = service.start(userId, phoneNumber);
        UUID verificationId = challenge.verificationId();
        assertThat(service.confirm(userId, verificationId)).isEqualTo(PhoneVerificationService.Status.VERIFIED);

        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            users.findByIdForUpdate(userId).orElseThrow();
            service.consumeForProfile(userId, phoneNumber, verificationId);
            status.setRollbackOnly();
        });
        assertThat(attempts.existsById(userId)).isTrue();

        transaction.executeWithoutResult(status -> {
            users.findByIdForUpdate(userId).orElseThrow();
            service.consumeForProfile(userId, phoneNumber, verificationId);
        });
        assertThat(attempts.existsById(userId)).isFalse();
    }

    @Test
    void rejectsOtherAccountRegardlessOfFormattingAndReleasesNumberAfterDetailsDeletion() {
        long owner = createUser();
        long applicant = createUser();
        saveDetails(owner, "01023456789");

        assertThat(service.start(owner, "010-2345-6789").verificationId()).isNotNull();
        assertDuplicate(() -> service.start(applicant, "010-2345-6789"));
        assertDuplicate(() -> service.start(applicant, "01023456789"));

        userDetails.deleteById(owner);
        assertThat(service.start(applicant, "010-2345-6789").verificationId()).isNotNull();
    }

    @Test
    void simultaneousSavesAllowOnlyTheFirstAccountToClaimTheNumber() throws Exception {
        long first = createUser();
        long second = createUser();
        String phone = "010-3456-7890";
        when(octomo.hasMessage(anyString(), anyString())).thenReturn(true);
        UUID firstProof = service.start(first, phone).verificationId();
        UUID secondProof = service.start(second, phone).verificationId();
        service.confirm(first, firstProof);
        service.confirm(second, secondProof);

        var transaction = new TransactionTemplate(transactionManager);
        var firstStored = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var owner = executor.submit(() -> transaction.executeWithoutResult(status -> {
                service.consumeForProfile(first, phone, firstProof);
                storeDetails(first, phone);
                firstStored.countDown();
                await(releaseFirst);
            }));
            try {
                await(firstStored);
                var contenderStarted = new CountDownLatch(1);
                var contender = executor.submit(() -> assertDuplicate(() ->
                        transaction.executeWithoutResult(status -> {
                            contenderStarted.countDown();
                            service.consumeForProfile(second, phone, secondProof);
                        })));
                await(contenderStarted);
                assertThrows(TimeoutException.class, () -> contender.get(200, TimeUnit.MILLISECONDS));
                releaseFirst.countDown();
                owner.get(5, TimeUnit.SECONDS);
                contender.get(5, TimeUnit.SECONDS);
            } finally {
                releaseFirst.countDown();
            }
        }
        assertThat(userDetails.existsById(first)).isTrue();
        assertThat(userDetails.existsById(second)).isFalse();
        assertThat(attempts.existsById(second)).isTrue();
    }

    @Test
    void uniqueIndexRejectsEquivalentNumbersOutsideTheProfileService() {
        new ResourceDatabasePopulator(new FileSystemResource("migration-phone-number-unique.sql"))
                .execute(dataSource);
        long first = createUser();
        long second = createUser();
        saveDetails(first, "01045678901");
        assertThrows(DataIntegrityViolationException.class, () -> saveDetails(second, "010-4567-8901"));
    }

    private long createUser() {
        Users user = Users.builder().oauthId(UUID.randomUUID().toString()).build();
        user.confirmAge(true, Users.AGE_DOCUMENT_VERSION);
        return users.saveAndFlush(user).getId();
    }

    private void saveDetails(long userId, String phone) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> storeDetails(userId, phone));
    }

    private void storeDetails(long userId, String phone) {
        userDetails.saveAndFlush(UserDetails.builder()
                .user(users.getReferenceById(userId))
                .realName("Phone verification test")
                .studentId("12345678")
                .age(20)
                .gender("MALE")
                .department("Test")
                .phoneNumber(phone)
                .build());
    }

    private static void assertDuplicate(Runnable operation) {
        assertThat(assertThrows(BusinessException.class, operation::run).getErrorCode())
                .isEqualTo(ErrorCode.PHONE_NUMBER_ALREADY_IN_USE);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating the phone race", e);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.irummate.domain")
    @EnableJpaRepositories(basePackageClasses = PhoneVerificationRepository.class)
    @Import(PhoneVerificationService.class)
    static class PersistenceConfiguration {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                    .withInitScript("db/test-init.sql");
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}
