package com.irummate.domain.auth.service;

import com.irummate.domain.auth.dto.SignupRequestDto;
import com.irummate.domain.auth.entity.PendingSignup;
import com.irummate.domain.auth.repository.PendingSignupRepository;
import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.domain.user.entity.AuthProvider;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class SignupService {
    private final EntityManager entityManager;
    private final PendingSignupRepository pending;
    private final UsersRepository users;
    private final PrivacyConsentService consents;
    private final AppleTokenCipher cipher;
    private final AppleCredentialService appleCredentials;
    private final Clock clock;

    // 아직 행이 없는 최초 인증도 직렬화한다. 가입 완료·재인증·만료 처리는 모두 임시 행부터 잠근다.
    public PendingSignup lockForLogin(AuthProvider provider, String oauthId) {
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(hashtextextended(:identity, 0))")
                .setParameter("identity", provider.name() + ":" + oauthId).getSingleResult();
        return pending.findByProviderAndOauthId(provider, oauthId)
                .orElseGet(() -> new PendingSignup(provider, oauthId));
    }

    public String issue(PendingSignup signup, String email, String appleRefreshToken) {
        String token = "signup_" + OpaqueTokens.generate();
        String encrypted = signup.getProvider() == AuthProvider.APPLE ? cipher.encrypt(appleRefreshToken) : null;
        signup.issue(OpaqueTokens.hash(token), email, encrypted, clock.instant());
        pending.save(signup);
        return token;
    }

    public Users complete(SignupRequestDto request) {
        PendingSignup signup = pending.findByTokenHash(OpaqueTokens.hash(request.signupToken()))
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_SIGNUP_TOKEN));
        if (!signup.isActive(clock.instant())
                || users.existsByProviderAndOauthId(signup.getProvider(), signup.getOauthId())) {
            throw new BusinessException(ErrorCode.INVALID_SIGNUP_TOKEN);
        }

        Users user = Users.builder().provider(signup.getProvider())
                .oauthId(signup.getOauthId()).email(signup.getEmail()).build();
        user.confirmAge(request.ageConfirmed(), request.ageDocumentVersion());
        users.save(user);
        var terms = request.termsOfService();
        var profile = request.profileCollection();
        consents.submitOnboarding(user.getId(), terms.agreed(), terms.documentVersion(),
                profile.agreed(), profile.documentVersion(), null, null);
        if (signup.getProvider() == AuthProvider.APPLE) {
            appleCredentials.storeEncrypted(user.getId(), signup.getAppleRefreshTokenEncrypted());
        }
        pending.delete(signup);
        return user;
    }

    @Transactional
    public void cancel(String token) {
        pending.findByTokenHash(OpaqueTokens.hash(token)).ifPresent(signup -> {
            if (signup.getProvider() == AuthProvider.APPLE) {
                // 가입은 즉시 막고, 외부 연결 해제는 정리 작업에서 처리한다.
                signup.cancel(clock.instant());
            } else {
                pending.delete(signup);
            }
        });
    }

    @Transactional
    public void purgeExpired(Long id) {
        var now = clock.instant();
        pending.lockExpired(id, now).ifPresent(signup -> {
            if (signup.getProvider() == AuthProvider.APPLE
                    && !users.existsByProviderAndOauthId(signup.getProvider(), signup.getOauthId())) {
                if (AppleCredentialService.revocationFailureExpired(signup.firstRevocationFailure(), now)) {
                    pending.delete(signup);
                    return;
                }
                try {
                    appleCredentials.revokeSignupToken(signup.getAppleRefreshTokenEncrypted());
                } catch (RuntimeException e) {
                    signup.retryRevocation(clock.instant());
                    log.warn("임시 Apple 인증 해제 실패. id={}, type={}", id, e.getClass().getSimpleName());
                    return;
                }
            }
            pending.delete(signup);
        });
    }
}
