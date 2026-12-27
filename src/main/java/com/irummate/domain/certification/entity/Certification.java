package com.irummate.domain.certification.entity;

import com.irummate.domain.user.entity.Users;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

@Entity
@Getter
@Table(
        name = "certifications",
        uniqueConstraints = @UniqueConstraint(name = "uk_certification_user_semester", columnNames = {"user_id", "semester"})
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Certification {

    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 외부 공개용 식별자. 최초 저장 시 발급하고 변경하지 않음
    @Column(name = "public_id", nullable = false, unique = true, updatable = false)
    @ColumnDefault("gen_random_uuid()")
    private UUID publicId;

    // 수정 시 버전을 증가시켜 동시 변경을 감지
    @Version
    @Column(nullable = false)
    @ColumnDefault("0")
    private Long version;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private Users user;

    @Column(nullable = false, length = 32)
    private String semester;

    @Column(name = "image_key", nullable = true, columnDefinition = "TEXT")
    private String imageKey;

    @Column(name = "image_deleted_at")
    private LocalDateTime imageDeletedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "certification_status", nullable = false, length = 20)
    private CertificationStatus certificationStatus = CertificationStatus.PENDING;

    @Column(name = "admin_comment", columnDefinition = "TEXT")
    private String adminComment;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewed_by")
    private Users reviewedBy;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Builder
    public Certification(Users user, String semester, String imageKey, CertificationStatus certificationStatus, String adminComment) {
        this.user = user;
        this.semester = semester;
        this.imageKey = imageKey;
        this.imageDeletedAt = null;
        this.certificationStatus = certificationStatus == null
                ? CertificationStatus.PENDING
                : certificationStatus;
        this.adminComment = adminComment;
    }

    @PrePersist
    protected void onCreate() {
        if (this.publicId == null) {
            this.publicId = UUID.randomUUID();
        }
        this.createdAt = LocalDateTime.now(SERVICE_ZONE);
    }

    public void approve(Users admin, String adminComment, LocalDateTime expiresAt) {
        this.certificationStatus = CertificationStatus.APPROVED;
        this.adminComment = adminComment;
        this.reviewedBy = admin;
        this.reviewedAt = LocalDateTime.now(SERVICE_ZONE);
        this.expiresAt = expiresAt;
    }

    public void reject(Users admin, String adminComment) {
        this.certificationStatus = CertificationStatus.REJECTED;
        this.adminComment = adminComment;
        this.reviewedBy = admin;
        this.reviewedAt = LocalDateTime.now(SERVICE_ZONE);
        this.expiresAt = null;
    }

    public void resubmit(String imageKey) {
        this.imageKey = imageKey;
        this.certificationStatus = CertificationStatus.PENDING;
        this.adminComment = null;
        this.reviewedBy = null;
        this.reviewedAt = null;
        this.expiresAt = null;
    }

    public void expire() {
        this.certificationStatus = CertificationStatus.EXPIRED;
    }
}
