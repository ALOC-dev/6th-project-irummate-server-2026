package com.irummate.domain.user.service;

import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.domain.user.entity.PhoneVerification;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.repository.PhoneVerificationRepository;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class PhoneVerificationService {
    private static final Duration CHALLENGE_LIFETIME = Duration.ofMinutes(5);
    private static final Duration SAVE_WINDOW = Duration.ofMinutes(10);
    private static final Duration START_COOLDOWN = Duration.ofSeconds(60);
    private static final Duration CHECK_COOLDOWN = Duration.ofSeconds(5);
    private static final int MAX_CHECKS = 5;

    private final PhoneVerificationRepository attempts;
    private final UserDetailsRepository userDetails;
    private final UsersRepository users;
    private final PrivacyConsentService consents;
    private final OctomoClient octomo;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final boolean required;

    public PhoneVerificationService(PhoneVerificationRepository attempts, UserDetailsRepository userDetails, UsersRepository users,
                                    PrivacyConsentService consents, OctomoClient octomo, Clock clock,
                                    PlatformTransactionManager transactionManager,
                                    @Value("${PHONE_VERIFICATION_REQUIRED:false}") boolean required) {
        this.attempts = attempts;
        this.userDetails = userDetails;
        this.users = users;
        this.consents = consents;
        this.octomo = octomo;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
        this.required = required;
    }

    @Transactional
    public Challenge start(Long userId, String phoneNumber) {
        lockEligibleUser(userId);
        consents.requireRequiredConsents(userId);
        String number = normalize(phoneNumber);
        requireAvailableNumber(userId, number);
        octomo.requireConfigured();
        Instant now = clock.instant();
        PhoneVerification attempt = attempts.findById(userId).orElseGet(() -> new PhoneVerification(userId));
        if (attempt.getCreatedAt() != null) {
            if (!attempt.isVerified() && attempt.getCheckCount() < MAX_CHECKS
                    && attempt.getExpiresAt().isAfter(now) && attempt.getPhoneNumber().equals(number)) {
                return challenge(attempt);
            }
            if (attempt.getCreatedAt().plus(START_COOLDOWN).isAfter(now)) {
                throw new BusinessException(ErrorCode.PHONE_VERIFICATION_RATE_LIMIT);
            }
        }

        attempt.start(number, now, now.plus(CHALLENGE_LIFETIME));
        attempts.save(attempt);
        return challenge(attempt);
    }

    public Status confirm(Long userId, UUID verificationId) {
        octomo.requireConfigured();
        // Commit the attempt limit before contacting Octomo. Do not hold a DB lock during HTTP I/O.
        VerificationCheck check = transactions.execute(transaction -> prepareCheck(userId, verificationId));
        if (check.status() != Status.PENDING) {
            return check.status();
        }
        if (!octomo.hasMessage(check.phoneNumber(), check.messageBody())) {
            return Status.PENDING;
        }

        return transactions.execute(transaction -> {
            lockEligibleUser(userId);
            consents.requireRequiredConsents(userId);
            Instant now = clock.instant();
            PhoneVerification attempt = findActive(userId, verificationId, now);
            if (attempt == null) {
                return Status.EXPIRED;
            }
            if (!attempt.isVerified()) {
                attempt.verify(now.plus(SAVE_WINDOW));
            }
            return Status.VERIFIED;
        });
    }

    // UserDetailsService locks the same user and consumes the proof in the profile save transaction.
    @Transactional(propagation = Propagation.MANDATORY)
    public void consumeForProfile(Long userId, String phoneNumber, UUID verificationId) {
        String number = normalize(phoneNumber);
        userDetails.lockPhoneNumberRegistration(number);
        requireAvailableNumber(userId, number);
        if (!required && verificationId == null) {
            return;
        }
        PhoneVerification attempt = findActive(userId, verificationId, clock.instant());
        if (attempt == null || !attempt.isVerified() || !attempt.getPhoneNumber().equals(number)) {
            throw new BusinessException(ErrorCode.PHONE_VERIFICATION_REQUIRED);
        }
        attempts.delete(attempt);
    }

    @Transactional
    public void deleteForUser(Long userId) {
        attempts.deleteById(userId);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    @Transactional
    public void cleanupExpired() {
        attempts.deleteExpired(clock.instant());
    }

    private VerificationCheck prepareCheck(Long userId, UUID verificationId) {
        lockEligibleUser(userId);
        consents.requireRequiredConsents(userId);
        Instant now = clock.instant();
        PhoneVerification attempt = findActive(userId, verificationId, now);
        if (attempt == null) {
            return new VerificationCheck(Status.EXPIRED, null, null);
        }
        if (attempt.isVerified()) {
            return new VerificationCheck(Status.VERIFIED, null, null);
        }
        if (attempt.getCheckCount() >= MAX_CHECKS) {
            return new VerificationCheck(Status.EXPIRED, null, null);
        }
        if (attempt.getLastCheckedAt() != null && attempt.getLastCheckedAt().plus(CHECK_COOLDOWN).isAfter(now)) {
            throw new BusinessException(ErrorCode.PHONE_VERIFICATION_RATE_LIMIT);
        }
        attempt.recordCheck(now);
        return new VerificationCheck(Status.PENDING, attempt.getPhoneNumber(), attempt.getMessageBody());
    }

    private PhoneVerification findActive(Long userId, UUID verificationId, Instant now) {
        if (verificationId == null) {
            return null;
        }
        return attempts.findById(userId)
                .filter(attempt -> attempt.getVerificationId().equals(verificationId) && attempt.getExpiresAt().isAfter(now))
                .orElse(null);
    }

    private void lockEligibleUser(Long userId) {
        var user = users.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
        if (user.getStatus() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }
        if (!user.hasAgeConfirmation()) {
            throw new BusinessException(ErrorCode.AGE_CONFIRMATION_REQUIRED);
        }
    }

    private static String normalize(String phoneNumber) {
        return phoneNumber.replaceAll("[^0-9]", "");
    }

    private void requireAvailableNumber(Long userId, String number) {
        if (userDetails.existsPhoneNumberForAnotherUser(number, userId)) {
            throw new BusinessException(ErrorCode.PHONE_NUMBER_ALREADY_IN_USE);
        }
    }

    private static Challenge challenge(PhoneVerification attempt) {
        return new Challenge(attempt.getVerificationId(), OctomoClient.RECIPIENT,
                attempt.getMessageBody(), attempt.getExpiresAt());
    }

    public enum Status { PENDING, VERIFIED, EXPIRED }

    public record Challenge(UUID verificationId, String recipient, String messageBody, Instant expiresAt) {}
    private record VerificationCheck(Status status, String phoneNumber, String messageBody) {}
}
