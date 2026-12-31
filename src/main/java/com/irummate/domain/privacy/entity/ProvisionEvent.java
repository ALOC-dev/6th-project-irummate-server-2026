package com.irummate.domain.privacy.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "privacy_provision_events")
public class ProvisionEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long providerId;
    @Column(nullable = false)
    private Long recipientId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private ConsentType consentType;
    private Long decisionId;
    @Column(nullable = false, length = 100)
    private String scopeKey;
    @Column(nullable = false)
    private Instant providedAt;

    protected ProvisionEvent() {}
}
