package com.irummate.domain.certification.repository;

import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.entity.CertificationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CertificationRepository extends JpaRepository<Certification, Long> {

    // 공개 UUID로 인증 요청 조회
    Optional<Certification> findByPublicId(UUID publicId);

    String ADMIN_FILTER = """
            where (:status is null or c.certificationStatus = :status)
              and (:semester is null or c.semester = :semester)
            """;
    String ADMIN_COUNT = "select count(c) from Certification c " + ADMIN_FILTER;

    @Query(value = """
            select c from Certification c
            join fetch c.user u
            left join fetch u.userDetails
            """ + ADMIN_FILTER + "order by c.createdAt desc, c.id desc",
            countQuery = ADMIN_COUNT)
    Page<Certification> findAdminCertifications(
            @Param("status") CertificationStatus status,
            @Param("semester") String semester,
            Pageable pageable
    );

    @Query(ADMIN_COUNT)
    long countAdminCertifications(@Param("status") CertificationStatus status, @Param("semester") String semester);

    Optional<Certification> findByUser_IdAndSemester(Long userId, String semester);

    List<Certification> findAllByUser_IdOrderByCreatedAtDesc(Long userId);

    Optional<Certification> findTopByUser_IdOrderByCreatedAtDesc(Long userId);

    boolean existsByUser_IdAndSemester(Long userId, String semester);

    // 현재 학기의 유효한 승인 인증 여부만 조회
    @Query("""
        SELECT COUNT(c) > 0 FROM Certification c
        WHERE c.user.id = :userId
            AND c.semester = :semester
            AND c.certificationStatus = CertificationStatus.APPROVED
            AND (c.expiresAt IS NULL OR c.expiresAt > :now)
    """)
    boolean existsApprovedCertification(
            @Param("userId") Long userId,
            @Param("semester") String semester,
            @Param("now") LocalDateTime now
    );

    @Query("""
        SELECT c.user.id FROM Certification c
        WHERE c.user.id IN :userIds AND c.semester = :semester
            AND c.certificationStatus = CertificationStatus.APPROVED
            AND (c.expiresAt IS NULL OR c.expiresAt > :now)
        """)
    List<Long> findApprovedUserIds(@Param("userIds") java.util.Collection<Long> userIds,
                                   @Param("semester") String semester, @Param("now") LocalDateTime now);

    void deleteAllByUser_Id(Long userId);

    @Query("select c from Certification c where c.imageKey is not null and coalesce(c.reviewedAt, c.createdAt) <= :cutoff order by c.id asc")
    List<Certification> findExpiredImageCandidates(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Certification c set c.imageKey = null, c.imageDeletedAt = :deletedAt, c.version = c.version + 1 where c.id = :id and c.imageKey = :expectedImageKey")
    int clearImageKeyIfMatches(@Param("id") Long id, @Param("expectedImageKey") String expectedImageKey, @Param("deletedAt") LocalDateTime deletedAt);



    // 지난 학기의 대기·승인 기록만 일괄 만료
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
    update Certification c
    set c.certificationStatus = :expiredStatus,
        c.version = c.version + 1
    where c.semester < :currentSemester
      and c.certificationStatus in :targetStatuses
    """)
    int expirePreviousSemesters(
            @Param("currentSemester") String currentSemester,
            @Param("targetStatuses") List<CertificationStatus> targetStatuses,
            @Param("expiredStatus") CertificationStatus expiredStatus
    );
}
