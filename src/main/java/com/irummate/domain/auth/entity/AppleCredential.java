package com.irummate.domain.auth.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;
import java.time.Instant;

@Entity
@Table(name = "apple_credentials")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AppleCredential {
    @Id
    private Long userId;
    @Column(nullable = false)
    private String clientId;
    @Column(nullable = false, columnDefinition = "text")
    private String encryptedRefreshToken;
    @Column(nullable = false)
    private boolean revocationPending;
    @Column(nullable = false)
    private Instant updatedAt;
    private Instant revocationFailedAt;
    @Version
    private Long version;

    public AppleCredential(Long userId, String clientId, String encrypted) {
        this.userId = userId;
        this.clientId = clientId;
        this.encryptedRefreshToken = encrypted;
        this.updatedAt = Instant.now();
    }

    public void requestRevocation() {
        revocationPending = true;
        updatedAt = Instant.now();
    }

    public void updateToken(String encrypted) {
        encryptedRefreshToken = encrypted;
        updatedAt = Instant.now();
    }

    public void recordRevocationFailure(Instant now) {
        if (revocationFailedAt == null) {
            revocationFailedAt = now;
        }
        updatedAt = now;
    }
}
