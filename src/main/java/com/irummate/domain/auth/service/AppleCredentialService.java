package com.irummate.domain.auth.service;

import com.irummate.domain.auth.entity.AppleCredential;
import com.irummate.domain.auth.repository.AppleCredentialRepository;
import com.irummate.global.config.AppleProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Duration;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class AppleCredentialService {
    public static final Duration FAILED_REVOCATION_RETENTION = Duration.ofDays(7);
    private final AppleCredentialRepository credentials;
    private final AppleTokenCipher cipher;
    private final AppleProperties properties;
    private final AppleOAuthClient client;

    @Transactional
    public void store(Long userId, String token) {
        storeEncrypted(userId, cipher.encrypt(token));
    }

    @Transactional
    public void storeEncrypted(Long userId, String encrypted) {
        var existing = credentials.findLocked(userId);
        if (existing.isPresent()) {
            if (existing.get().isRevocationPending()) throw new IllegalStateException("Apple revocation is pending");
            existing.get().updateToken(encrypted);
        } else {
            credentials.save(new AppleCredential(userId, properties.getClientId(), encrypted));
        }
    }

    @Transactional
    public void requestRevocation(Long userId) {
        credentials.findById(userId).ifPresent(AppleCredential::requestRevocation);
    }

    public void revokeSignupToken(String encrypted) {
        client.revoke(properties.getClientId(), cipher.decrypt(encrypted));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = AppleRevocationFailure.class)
    public void revokePending(Long userId) {
        credentials.findLocked(userId).filter(AppleCredential::isRevocationPending).ifPresent(credential -> {
            if (revocationFailureExpired(credential.getRevocationFailedAt(), Instant.now())) {
                credentials.delete(credential);
                return;
            }
            try {
                client.revoke(credential.getClientId(), cipher.decrypt(credential.getEncryptedRefreshToken()));
            } catch (RuntimeException failure) {
                credential.recordRevocationFailure(Instant.now());
                throw new AppleRevocationFailure(failure);
            }
            credentials.delete(credential);
        });
    }

    static boolean revocationFailureExpired(Instant firstFailure, Instant now) {
        return firstFailure != null && !firstFailure.plus(FAILED_REVOCATION_RETENTION).isAfter(now);
    }

    static class AppleRevocationFailure extends RuntimeException {
        AppleRevocationFailure(RuntimeException cause) {
            super("Apple token revocation failed", cause);
        }
    }
}
