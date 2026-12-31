package com.irummate.domain.privacy.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "privacy_consent_history", indexes = @Index(
        name = "idx_privacy_consent_history_scoped", columnList = "user_id, consent_type, scope_key, id DESC"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ConsentHistory {
    public ConsentType getConsentType() { return consentType; }
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "consent_type", nullable = false, updatable = false, length = 50)
    private ConsentType consentType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private ConsentChoice.Action action;

    @Column(name = "document_version", nullable = false, updatable = false, length = 20)
    private String documentVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @org.hibernate.annotations.ColumnDefault("'GLOBAL'")
    @Column(name = "scope_key", nullable = false, length = 100, updatable = false)
    private String scopeKey = "GLOBAL";

    public Long getId() { return id; }
    public String getScopeKey() { return scopeKey; }
    public Long getUserId() { return userId; }

    public ConsentHistory(Long userId, ConsentType type, ConsentChoice.Action action, String version, Instant at) {
        this(userId, type, action, version, at, "GLOBAL");
    }

    public ConsentHistory(Long userId, ConsentType type, ConsentChoice.Action action, String version, Instant at, String scopeKey) {
        this.scopeKey = scopeKey;
        this.userId = userId;
        this.consentType = type;
        this.action = action;
        this.documentVersion = version;
        this.createdAt = at;
    }

    public boolean matches(ConsentChoice.Action expectedAction, String version) {
        return action == expectedAction && documentVersion.equals(version);
    }

    public ConsentChoice choice() {
        return new ConsentChoice(action.status(), documentVersion, createdAt);
    }
}
