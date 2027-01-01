package com.irummate.domain.user.service;

import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.domain.user.entity.PhoneVerification;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.PhoneVerificationRepository;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PhoneVerificationServiceTest {
    private static final long USER_ID = 42L;
    private static final long OTHER_USER_ID = 43L;
    private static final String PHONE = "010-1234-5678";
    private static final Instant ISSUE_TIME = Instant.parse("2026-01-01T00:00:00Z");

    private final PhoneVerificationRepository attempts = mock(PhoneVerificationRepository.class);
    private final UserDetailsRepository userDetails = mock(UserDetailsRepository.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final PrivacyConsentService consents = mock(PrivacyConsentService.class);
    private final OctomoClient octomo = mock(OctomoClient.class);
    private final Clock clock = mock(Clock.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final AtomicReference<PhoneVerification> saved = new AtomicReference<>();
    private final PhoneVerificationService service =
            new PhoneVerificationService(attempts, userDetails, users, consents, octomo, clock, transactionManager, true);

    @BeforeEach
    void configureRepository() {
        Users user = mock(Users.class);
        when(user.hasAgeConfirmation()).thenReturn(true);
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(OTHER_USER_ID)).thenReturn(Optional.of(user));
        when(clock.instant()).thenReturn(ISSUE_TIME);
        when(transactionManager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(attempts.findById(USER_ID)).thenAnswer(call -> Optional.ofNullable(saved.get()));
        when(attempts.save(any(PhoneVerification.class))).thenAnswer(call -> {
            PhoneVerification attempt = call.getArgument(0);
            saved.set(attempt);
            return attempt;
        });
        doAnswer(call -> {
            saved.set(null);
            return null;
        }).when(attempts).delete(any(PhoneVerification.class));
    }

    @Test
    void waitsForTheSmsAndThenAllowsOnlyOneSaveForTheVerifiedNumber() {
        var challenge = service.start(USER_ID, PHONE);
        assertThat(challenge.messageBody()).startsWith("이룸매이트 ");
        when(octomo.hasMessage("01012345678", challenge.messageBody())).thenReturn(false, true);

        assertThat(service.confirm(USER_ID, challenge.verificationId())).isEqualTo(PhoneVerificationService.Status.PENDING);
        assertRequired(USER_ID, PHONE, challenge.verificationId());

        when(clock.instant()).thenReturn(ISSUE_TIME.plusSeconds(5));
        assertThat(service.confirm(USER_ID, challenge.verificationId())).isEqualTo(PhoneVerificationService.Status.VERIFIED);
        assertRequired(USER_ID, "010-9999-8888", challenge.verificationId());
        assertRequired(OTHER_USER_ID, PHONE, challenge.verificationId());

        service.consumeForProfile(USER_ID, PHONE, challenge.verificationId());
        assertRequired(USER_ID, PHONE, challenge.verificationId());
    }

    @Test
    void expiredChallengeIsNeverSentToTheProvider() {
        var challenge = service.start(USER_ID, PHONE);
        when(clock.instant()).thenReturn(challenge.expiresAt());

        assertThat(service.confirm(USER_ID, challenge.verificationId())).isEqualTo(PhoneVerificationService.Status.EXPIRED);
        assertRequired(USER_ID, PHONE, challenge.verificationId());
        verify(octomo, never()).hasMessage(any(), any());
    }

    @Test
    void reusesAnActiveRequestAndRejectsRapidConfirmations() {
        var challenge = service.start(USER_ID, PHONE);
        assertThat(service.start(USER_ID, "01012345678")).isEqualTo(challenge);
        service.confirm(USER_ID, challenge.verificationId());

        var exception = assertThrows(BusinessException.class, () -> service.confirm(USER_ID, challenge.verificationId()));
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PHONE_VERIFICATION_RATE_LIMIT);
    }

    @Test
    void rolloutFlagLetsExistingClientsSaveWithoutAProof() {
        var optional = new PhoneVerificationService(attempts, userDetails, users, consents, octomo, clock, transactionManager, false);
        optional.consumeForProfile(USER_ID, PHONE, null);
        verifyNoInteractions(attempts);
        assertRequired(USER_ID, PHONE, null);
    }

    @Test
    void duplicateNumberIsRejectedBeforeStartingOctomoVerification() {
        when(userDetails.existsPhoneNumberForAnotherUser("01012345678", USER_ID)).thenReturn(true);
        var exception = assertThrows(BusinessException.class, () -> service.start(USER_ID, PHONE));
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PHONE_NUMBER_ALREADY_IN_USE);
        verifyNoInteractions(octomo, attempts);
    }

    private void assertRequired(long userId, String number, UUID verificationId) {
        var exception = assertThrows(BusinessException.class, () -> service.consumeForProfile(userId, number, verificationId));
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PHONE_VERIFICATION_REQUIRED);
    }
}
