package com.irummate.domain.user.service;

import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.PhoneVerificationRepository;
import com.irummate.domain.user.repository.UsersRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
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
    @Autowired private UsersRepository users;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoBean private PrivacyConsentService consents;
    @MockitoBean private OctomoClient octomo;

    @Test
    void confirmedProofSurvivesRollbackAndIsDeletedOnCommit() {
        when(octomo.hasMessage(anyString(), anyString())).thenReturn(true);
        Users user = Users.builder()
                .oauthId(UUID.randomUUID().toString())
                .email("phone-verification@example.test")
                .nickname("phone-verification")
                .build();
        user.confirmAge(true, Users.AGE_DOCUMENT_VERSION);
        long userId = users.saveAndFlush(user).getId();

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
