package com.irummate.domain.recruitment.repository;

import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;
import com.irummate.domain.recruitment.entity.RecruitmentVisibility;
import com.irummate.domain.recruitment.entity.RecruitmentStatus;
import com.irummate.domain.recruitment.entity.Recruitments;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RecruitmentsRepository extends JpaRepository<Recruitments, Long> {

    Optional<Recruitments> findByPublicId(UUID publicId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
    SELECT r
    FROM Recruitments r
    WHERE r.publicId = :recruitmentId
    """)
    Optional<Recruitments> findByPublicIdForUpdate(
            @Param("recruitmentId") UUID recruitmentId
    );

    // 탈퇴·제재가 겹쳐도 같은 순서로 모집글을 잠가 참여·취소와 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select r from Recruitments r
        where r.activityAt > :now
          and (
              (r.status in :activeStatuses and (
                  r.author.id = :userId or exists (
                      select p.id from RecruitmentParticipants p
                      where p.recruitment = r and p.user.id = :userId
                        and p.status = com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus.JOINED
                        and p.role = com.irummate.domain.recruitment.entity.RecruitmentParticipantRole.MEMBER
                  )
              ))
              or (r.author.id = :userId
                  and r.status = com.irummate.domain.recruitment.entity.RecruitmentStatus.CANCELLED
                  and r.visibility = com.irummate.domain.recruitment.entity.RecruitmentVisibility.VISIBLE)
          )
        order by r.id
        """)
    List<Recruitments> findBeforeActivityForAccountCleanup(
            @Param("userId") Long userId,
            @Param("now") LocalDateTime now,
            @Param("activeStatuses") List<RecruitmentStatus> activeStatuses
    );

    // 탈퇴 시 작성한 모든 글과 정리할 참여 글을 한 번에 ID 순으로 잠근다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select r from Recruitments r
        where r.author.id = :userId
           or (r.activityAt > :now
               and r.status in :activeStatuses
               and exists (
                   select p.id from RecruitmentParticipants p
                   where p.recruitment = r and p.user.id = :userId
                     and p.status = com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus.JOINED
                     and p.role = com.irummate.domain.recruitment.entity.RecruitmentParticipantRole.MEMBER
               ))
        order by r.id
        """)
    List<Recruitments> findForWithdrawal(
            @Param("userId") Long userId,
            @Param("now") LocalDateTime now,
            @Param("activeStatuses") List<RecruitmentStatus> activeStatuses
    );

    // 마감 사유와 무관하게 시작이 임박한 공개 글을 잠가 수정·취소와 직렬화
    @Query(value = """
            SELECT *
            FROM recruitments
            WHERE visibility = 'VISIBLE' AND status IN ('OPEN', 'CLOSED')
              AND activity_reminded = false
              AND activity_at > :now AND activity_at <= :remindThrough
            ORDER BY activity_at, id
            LIMIT :batchSize FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Recruitments> findActivitiesToRemind(@Param("now") LocalDateTime now,
                                              @Param("remindThrough") LocalDateTime remindThrough,
                                              @Param("batchSize") int batchSize);

    // 알림 등록 여부만 바꾸고 게시글의 수정 일자는 유지
    @Modifying
    @Query("update Recruitments r set r.activityReminded = true where r.id in :ids")
    int markActivitiesReminded(@Param("ids") List<Long> ids);



    // 작성자, 내 참여 이력, 즐겨찾기, 참여 제한을 상세 조회 한 번에 가져온다.
    @Query("""
        select r as recruitment,
               p.status as participantStatus,
               p.removalReason as removalReason,
               case when b.id is not null then true else false end as bookmarked,
               case when incoming.id is not null then true else false end as blockedByAuthor
        from Recruitments r
        join fetch r.author a
        left join RecruitmentParticipants p on p.recruitment = r and p.user.id = :userId
        left join RecruitmentBookmarks b on b.recruitment = r and b.user.id = :userId
        left join UserBlock incoming on incoming.blocker.id = a.id and incoming.blocked.id = :userId
        where r.publicId = :recruitmentId
          and (a.id = :userId or (
              r.visibility = :visibility
              and not exists (
                  select ub.id from UserBlock ub
                  where ub.blocker.id = :userId and ub.blocked.id = a.id
              )
          ))
        """)
    Optional<RecruitmentDetailRow> findVisibleDetail(
            @Param("userId") Long userId,
            @Param("recruitmentId") UUID recruitmentId,
            @Param("visibility") RecruitmentVisibility visibility
    );

    // 커서보다 오래된 글만 조회. 내 참여·즐겨찾기와 작성자 필드를 함께 조회
    // 내가 차단한 작성자의 글은 제외하고, 나를 차단한 작성자의 글은 참여 제한만 표시한다.
    // 첫 페이지의 null 커서도 PostgreSQL이 타입을 알 수 있도록 UUID로 명시
    @Query("""
        select r as recruitment,
               a.id as authorId,
               a.nickname as authorNickname,
               case when a.status = com.irummate.domain.user.entity.UserStatus.WITHDRAWN then true else false end as authorWithdrawn,
               case when a.status = com.irummate.domain.user.entity.UserStatus.BANNED then true else false end as authorBanned,
               a.profileImageUrl as authorProfileImageUrl,
               p.status as participantStatus,
               case when b.id is not null then true else false end as bookmarked,
               case when incoming.id is not null then true else false end as blockedByAuthor
        from Recruitments r
        join r.author a
        left join RecruitmentParticipants p
            on p.recruitment = r
            and p.user.id = :userId
        left join RecruitmentBookmarks b
            on b.recruitment = r
            and b.user.id = :userId
        left join UserBlock incoming on incoming.blocker.id = a.id and incoming.blocked.id = :userId
        where r.visibility = :visibility
          and not exists (
              select ub.id from UserBlock ub
              where ub.blocker.id = :userId and ub.blocked.id = a.id
          )
          and (:category is null or r.category = :category)
          and (
              cast(:cursorId as java.util.UUID) is null
              or r.createdAt < :cursorCreatedAt
              or (r.createdAt = :cursorCreatedAt and r.publicId < :cursorId)
          )
        order by r.createdAt desc, r.publicId desc
        """)
    List<RecruitmentListRow> findRecruitmentList(
            @Param("userId") Long userId,
            @Param("category") RecruitmentCategory category,
            @Param("visibility") RecruitmentVisibility visibility,
            @Param("cursorCreatedAt") LocalDateTime cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable
    );


    // 24시간 이내 마감 또는 정원 80% 이상인 모집 중 글만 선별한 뒤 페이징
    // 최신순과 같은 단방향 차단 조건을 페이지 조회에 적용한다.
    // 인원은 작성자 포함. 나눗셈 대신 long 곱셈으로 비율과 큰 정원을 정확하게 비교
    @Query("""
        select r as recruitment,
               a.id as authorId,
               a.nickname as authorNickname,
               case when a.status = com.irummate.domain.user.entity.UserStatus.WITHDRAWN then true else false end as authorWithdrawn,
               case when a.status = com.irummate.domain.user.entity.UserStatus.BANNED then true else false end as authorBanned,
               a.profileImageUrl as authorProfileImageUrl,
               p.status as participantStatus,
               case when b.id is not null then true else false end as bookmarked,
               case when incoming.id is not null then true else false end as blockedByAuthor
        from Recruitments r
        join r.author a
        left join RecruitmentParticipants p
            on p.recruitment = r and p.user.id = :userId
        left join RecruitmentBookmarks b
            on b.recruitment = r and b.user.id = :userId
        left join UserBlock incoming on incoming.blocker.id = a.id and incoming.blocked.id = :userId
        where r.visibility = :visibility
          and not exists (
              select ub.id from UserBlock ub
              where ub.blocker.id = :userId and ub.blocked.id = a.id
          )
          and r.status = :status
          and r.deadlineAt > :now
          and r.activityAt > :now
          and r.nowParticipants < r.maxParticipants
          and (:category is null or r.category = :category)
          and (
              r.deadlineAt <= :closingBefore
              or cast(r.nowParticipants as long) * 100 >= cast(r.maxParticipants as long) * 80
          )
          and (
              cast(:cursorId as java.util.UUID) is null
              or r.deadlineAt > :cursorDeadlineAt
              or (r.deadlineAt = :cursorDeadlineAt and r.publicId < :cursorId)
          )
        order by r.deadlineAt asc, r.publicId desc
        """)
    List<RecruitmentListRow> findClosingSoonRecruitmentList(
            @Param("userId") Long userId,
            @Param("category") RecruitmentCategory category,
            @Param("visibility") RecruitmentVisibility visibility,
            @Param("status") RecruitmentStatus status,
            @Param("now") LocalDateTime now,
            @Param("closingBefore") LocalDateTime closingBefore,
            @Param("cursorDeadlineAt") LocalDateTime cursorDeadlineAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable
    );

    // 활동 시작 시각이 지난 글을 일괄 종료. 다른 요청이 잠근 글은 다음 실행에서 처리
    @Modifying
    @Query(value = """
        WITH target AS (
            SELECT id
            FROM recruitments
            WHERE status IN ('OPEN', 'CLOSED')
              AND activity_at <= :now
            ORDER BY activity_at, id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
        )
        UPDATE recruitments r
        SET status = 'ENDED',
            completed_at = :now,
            closed_at = CASE WHEN r.status = 'OPEN' THEN :now ELSE r.closed_at END,
            updated_at = :now
        FROM target t
        WHERE r.id = t.id
        """, nativeQuery = true)
    int endRecruitmentsInBatch(
            @Param("now") LocalDateTime now,
            @Param("batchSize") int batchSize
    );

    // 활동 시작 전 마감 시각이 지난 글만 일괄 마감. 엔티티 콜백 대신 수정 시각도 직접 갱신
    @Modifying
    @Query(value = """
        WITH target AS (
            SELECT id
            FROM recruitments
            WHERE status = 'OPEN'
              AND deadline_at <= :now
              AND activity_at > :now
            ORDER BY deadline_at, id
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
        )
        UPDATE recruitments r
        SET status = 'CLOSED',
            close_reason = 'DEADLINE',
            closed_at = :now,
            updated_at = :now
        FROM target t
        WHERE r.id = t.id
        """, nativeQuery = true)
    int closeRecruitmentsByDeadlineInBatch(
            @Param("now") LocalDateTime now,
            @Param("batchSize") int batchSize
    );

    public interface RecruitmentListRow {
        Recruitments getRecruitment();
        Long getAuthorId();
        String getAuthorNickname();
        boolean isAuthorWithdrawn();
        boolean isAuthorBanned();
        String getAuthorProfileImageUrl();
        RecruitmentParticipantStatus getParticipantStatus();
        boolean isBookmarked();
        boolean isBlockedByAuthor();
    }

    interface RecruitmentDetailRow {
        Recruitments getRecruitment();
        RecruitmentParticipantStatus getParticipantStatus();
        String getRemovalReason();
        boolean isBookmarked();
        boolean isBlockedByAuthor();
    }
}
