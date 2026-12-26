package com.irummate.domain.report.repository;

import com.irummate.domain.report.entity.Report;
import com.irummate.domain.report.entity.ReportSourceType;
import com.irummate.domain.report.entity.ReportStatus;
import com.irummate.domain.user.entity.UserStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface ReportRepository extends JpaRepository<Report, Long> {
    // 회원 엔티티 전체 대신 관리자 응답에 필요한 컬럼만 조회한다.
    interface ReportView {
        Long getReportId();
        Long getReporterId();
        String getReporterNickname();
        Long getReportedId();
        String getReportedNickname();
        ReportSourceType getSourceType();
        String getReason();
        LocalDateTime getCreatedAt();
        UserStatus getReporterStatus(); UserStatus getReportedStatus(); String getSourceId(); ReportStatus getStatus(); LocalDateTime getReviewedAt(); String getAdminNote();
    }

    @Query(value = """
            SELECT r.id AS reportId, reporter.id AS reporterId, reporter.nickname AS reporterNickname,
                   reported.id AS reportedId, reported.nickname AS reportedNickname,
                   r.sourceType AS sourceType, r.reason AS reason, r.createdAt AS createdAt
            FROM Report r JOIN r.reporter reporter JOIN r.reported reported
            ORDER BY r.createdAt DESC, r.id DESC
            """, countQuery = "SELECT COUNT(r) FROM Report r")
    default Page<ReportView> findReports(Pageable pageable) { return findReports(null,null,null,pageable); }
    @Query(value="SELECT r.id AS reportId, reporter.id AS reporterId, reporter.nickname AS reporterNickname, reported.id AS reportedId, reported.nickname AS reportedNickname, r.sourceType AS sourceType, r.reason AS reason, r.createdAt AS createdAt, reporter.status AS reporterStatus, reported.status AS reportedStatus, r.sourceId AS sourceId, r.status AS status, r.reviewedAt AS reviewedAt, r.adminNote AS adminNote FROM Report r JOIN r.reporter reporter JOIN r.reported reported WHERE (:status IS NULL OR r.status=:status) AND (:sourceType IS NULL OR r.sourceType=:sourceType) AND (:reportedUserId IS NULL OR reported.id=:reportedUserId) ORDER BY r.createdAt DESC, r.id DESC", countQuery="SELECT COUNT(r) FROM Report r JOIN r.reported reported WHERE (:status IS NULL OR r.status=:status) AND (:sourceType IS NULL OR r.sourceType=:sourceType) AND (:reportedUserId IS NULL OR reported.id=:reportedUserId)")
    Page<ReportView> findReports(@Param("status") ReportStatus status, @Param("sourceType") ReportSourceType sourceType, @Param("reportedUserId") Long reportedUserId, Pageable pageable);

    @Query("""
            SELECT r.id AS reportId, reporter.id AS reporterId, reporter.nickname AS reporterNickname,
                   reported.id AS reportedId, reported.nickname AS reportedNickname,
                   r.sourceType AS sourceType, r.reason AS reason, r.createdAt AS createdAt, reporter.status AS reporterStatus, reported.status AS reportedStatus, r.sourceId AS sourceId, r.status AS status, r.reviewedAt AS reviewedAt, r.adminNote AS adminNote
            FROM Report r JOIN r.reporter reporter JOIN r.reported reported
            WHERE r.id = :reportId
            """)
    Optional<ReportView> findReport(@Param("reportId") Long reportId);
    boolean existsByReporter_IdAndReported_IdAndCreatedAtAfter(Long reporterId, Long reportedId, LocalDateTime after);
    long countByReporter_IdAndCreatedAtAfter(Long reporterId, LocalDateTime after);
}
