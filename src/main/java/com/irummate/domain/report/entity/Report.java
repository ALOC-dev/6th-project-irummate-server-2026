package com.irummate.domain.report.entity;

import com.irummate.domain.user.entity.Users;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Table(name = "user_reports", indexes = {
        @Index(name = "idx_user_reports_created_id", columnList = "created_at DESC, id DESC"),
        @Index(name = "idx_user_reports_reporter_reported_created", columnList = "reporter_id, reported_id, created_at DESC"),
        @Index(name = "idx_user_reports_reporter_created", columnList = "reporter_id, created_at DESC"),
        @Index(name = "idx_user_reports_status_created", columnList = "status, created_at DESC")
})
@Check(name = "ck_user_reports_not_self", constraints = "reporter_id <> reported_id")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Report {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reporter_id", nullable = false, foreignKey = @ForeignKey(name = "fk_user_reports_reporter"))
    private Users reporter; // 신고한 회원

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reported_id", nullable = false, foreignKey = @ForeignKey(name = "fk_user_reports_reported"))
    private Users reported; // 신고당한 회원

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 30)
    private ReportSourceType sourceType;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
    @Enumerated(EnumType.STRING) @Column(nullable=false, length=20) @ColumnDefault("'PENDING'") private ReportStatus status = ReportStatus.PENDING;
    @Column(name="source_id", length=64) private String sourceId;
    @Column(name="reviewed_by") private Long reviewedBy;
    @Column(name="reviewed_at") private LocalDateTime reviewedAt;
    @Column(name="admin_note", length=500) private String adminNote;

    public Report(Users reporter, Users reported, ReportSourceType sourceType, String reason) {
        this(reporter, reported, sourceType, null, reason);
    }
    public Report(Users reporter, Users reported, ReportSourceType sourceType, String sourceId, String reason) {
        this.reporter = reporter;
        this.reported = reported;
        this.sourceType = sourceType;
        this.sourceId = sourceId == null || sourceId.isBlank() ? null : sourceId.strip();
        this.reason = reason.strip();
    }
    public void review(ReportStatus status, Long adminId, String adminNote, LocalDateTime now) {
        if (status == null || status == ReportStatus.PENDING) throw new com.irummate.global.exception.BusinessException(com.irummate.global.exception.ErrorCode.INVALID_INPUT, "유효한 처리 상태를 선택해주세요.");
        this.status=status; this.reviewedBy=adminId; this.reviewedAt=now; this.adminNote=adminNote==null||adminNote.isBlank()?null:adminNote.strip();
    }

    // DB에는 서버의 한국 시간으로 접수 시각을 기록한다.
    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }
}
