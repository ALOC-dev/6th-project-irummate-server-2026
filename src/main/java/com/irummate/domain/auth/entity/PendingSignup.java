package com.irummate.domain.auth.entity;

import com.irummate.domain.user.entity.AuthProvider;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "pending_signups",
        uniqueConstraints = @UniqueConstraint(name = "uk_pending_signup_identity", columnNames = {"provider", "oauth_id"}),
        indexes = @Index(name = "idx_pending_signups_expiry", columnList = "expires_at, id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PendingSignup {
    public static final int TTL_SECONDS = 600;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 취소 후 Apple 연결 해제를 기다리는 동안에는 가입 토큰을 보관하지 않는다.
    @Column(name = "token_hash", unique = true, length = 64)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private AuthProvider provider;

    @Column(name = "oauth_id", nullable = false, updatable = false)
    private String oauthId;

    private String email;

    @Column(name = "apple_refresh_token_encrypted", columnDefinition = "text")
    private String appleRefreshTokenEncrypted;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    private Instant revocationRetryAt;
    private Instant revocationFailedAt;

    public PendingSignup(AuthProvider provider, String oauthId) {
        this.provider = provider;
        this.oauthId = oauthId;
    }

    public void issue(String hash, String email, String encryptedToken, Instant now) {
        // Apple은 최초 인증 때만 이메일을 줄 수 있다. 유효한 가입 시도를 다시 시작할 때만 유지한다.
        if (email != null || provider != AuthProvider.APPLE || !isActive(now)) {
            this.email = email;
        }
        this.tokenHash = hash;
        this.appleRefreshTokenEncrypted = encryptedToken;
        this.createdAt = now;
        this.expiresAt = now.plusSeconds(TTL_SECONDS);
        this.revocationRetryAt = null;
        this.revocationFailedAt = null;
    }

    public boolean isActive(Instant now) {
        return tokenHash != null && expiresAt.isAfter(now);
    }

    public void cancel(Instant now) {
        tokenHash = null;
        email = null;
        expiresAt = now;
    }

    public void retryRevocation(Instant now) {
        tokenHash = null;
        email = null;
        Instant firstFailure = firstRevocationFailure();
        revocationFailedAt = firstFailure == null ? now : firstFailure;
        revocationRetryAt = now.plusSeconds(300);
    }

    public Instant firstRevocationFailure() {
        if (revocationFailedAt == null && revocationRetryAt != null) {
            return expiresAt;
        }
        return revocationFailedAt;
    }
}
