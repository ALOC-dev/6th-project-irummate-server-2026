package com.irummate.domain.certification.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "certification_image_cleanup")
public class CertificationImageCleanup {
    @Id
    @Column(name = "image_key", columnDefinition = "text")
    private String imageKey;
    @Column(name = "due_at", nullable = false)
    private Instant dueAt;

    protected CertificationImageCleanup() {}
}
