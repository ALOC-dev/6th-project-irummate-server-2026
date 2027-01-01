package com.irummate.domain.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "phone_verifications", indexes = @Index(name = "idx_phone_verifications_expiry", columnList = "expires_at"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PhoneVerification {
    @Id
    private Long userId;

    @Column(nullable = false)
    private UUID verificationId;

    @Column(nullable = false, length = 11)
    private String phoneNumber;

    @Column(nullable = false, length = 80)
    private String messageBody;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;

    private Instant lastCheckedAt;
    private int checkCount;
    private boolean verified;

    public PhoneVerification(Long userId) {
        this.userId = userId;
    }

    public void start(String phoneNumber, Instant now, Instant expiresAt) {
        this.verificationId = UUID.randomUUID();
        this.phoneNumber = phoneNumber;
        this.messageBody = "이룸매이트 " + UUID.randomUUID();
        this.createdAt = now;
        this.expiresAt = expiresAt;
        this.lastCheckedAt = null;
        this.checkCount = 0;
        this.verified = false;
    }

    public void recordCheck(Instant now) {
        this.lastCheckedAt = now;
        this.checkCount++;
    }

    public void verify(Instant expiresAt) {
        this.verified = true;
        this.expiresAt = expiresAt;
    }
}
