package com.irummate.domain.matching.repository;

import com.irummate.domain.matching.entity.MatchRequests;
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

@Repository
public interface MatchRepository extends JpaRepository<MatchRequests, Long> {

    interface PairIdentity {
        Long getLow();
        Long getHigh();
        java.util.UUID getRef();
        Long getRevision();
    }

    @Query("""
        select m.userLow.id as low, m.userHigh.id as high, m.pairRef as ref, m.contactRevision as revision
        from MatchRequests m where m.pairRef = :ref
        """)
    Optional<PairIdentity> findParticipants(java.util.UUID ref);

    @Query("""
        select m.userLow.id as low, m.userHigh.id as high, m.pairRef as ref, m.contactRevision as revision
        from MatchRequests m where m.userLow.id = :low and m.userHigh.id = :high and m.pairRef is not null
        """)
    Optional<PairIdentity> findPairIdentity(Long low, Long high);

    @Query("""
        select m from MatchRequests m where m.confirmedSemester = :semester and m.pairRef is not null
        and (m.userLow.id = :actor or m.userHigh.id = :actor)
        """)
    List<MatchRequests> findConfirmedPairs(Long actor, String semester);

    Optional<MatchRequests> findByPairRef(java.util.UUID pairRef);

    // 탈퇴 시 확정·거절 등과 순서를 맞춰 매칭 요청을 잠근 뒤 정리한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT mr FROM MatchRequests mr
            WHERE mr.userLow.id = :userId OR mr.userHigh.id = :userId
            ORDER BY mr.id
            """)
    List<MatchRequests> findAllForWithdrawal(@Param("userId") Long userId);

    // 후보자를 추천하는 쿼리
    // MatchRequest의 상태를 recommended로 변경
    // 다른 트랜잭션(확정, 하트/거절, 상대의 추천, 관리자 제재)이 이 행을 잠그고 있으면
    // 기다리지 않고 건너뜀(SKIP LOCKED) → 0을 반환하므로 호출부는 다음 후보로 넘어감
    // 잠긴 행을 기다리지 않으므로 match()가 데드락이나 잠금 타임아웃으로 전체 롤백되지 않음
    // FOR NO KEY UPDATE: 일반 UPDATE와 같은 잠금 수준이며, FK 검사의 KEY SHARE 잠금과는 충돌하지 않음
    @Modifying
    @Query(value = """
    UPDATE match_requests mr
    SET
        user_low_status = CASE
           WHEN mr.user_low_id = :userId
           THEN 'RECOMMENDED'
           ELSE mr.user_low_status
       END,
       user_high_status = CASE
           WHEN mr.user_high_id = :userId
           THEN 'RECOMMENDED'
           ELSE mr.user_high_status
       END,
       user_low_recommended_at = CASE
           WHEN mr.user_low_id = :userId
           THEN :recommendedAt
           ELSE mr.user_low_recommended_at
       END,
       user_high_recommended_at = CASE
           WHEN mr.user_high_id = :userId
           THEN :recommendedAt
           ELSE mr.user_high_recommended_at
       END,
       user_low_replenished = CASE
           WHEN mr.user_low_id = :userId THEN :replenished
           ELSE mr.user_low_replenished
       END,
       user_high_replenished = CASE
           WHEN mr.user_high_id = :userId THEN :replenished
           ELSE mr.user_high_replenished
       END
    WHERE mr.match_request_id = :matchRequestId
        AND mr.match_request_id IN (
            SELECT locked.match_request_id
            FROM match_requests locked
            WHERE locked.match_request_id = :matchRequestId
            FOR NO KEY UPDATE SKIP LOCKED
        )
        AND (
            (
                mr.user_low_id = :userId
                AND mr.user_low_status = 'NONE'
                AND mr.user_high_status IN ('NONE', 'RECOMMENDED')
                AND EXISTS (
                    SELECT 1
                    FROM users u
                    JOIN user_preferences up ON up.user_id = u.id
                    WHERE u.id = mr.user_high_id
                        AND u.status = 'ACTIVE'
                        AND u.role = 'USER'
          AND u.nickname IS NOT NULL
                        AND up.is_completed = true
                        AND up.is_matched = false
                        AND EXISTS (
                            SELECT 1 FROM certifications c
                            WHERE c.user_id = u.id
                                AND c.semester = :semester
                                AND c.certification_status = 'APPROVED'
                                AND (c.expires_at IS NULL OR c.expires_at > :recommendedAt)
                        )
                )
        )
        OR
        (
            mr.user_high_id = :userId
            AND mr.user_high_status = 'NONE'
            AND mr.user_low_status IN ('NONE', 'RECOMMENDED')
            AND EXISTS (
                SELECT 1
                FROM users u
                JOIN user_preferences up ON up.user_id = u.id
                WHERE u.id = mr.user_low_id
                    AND u.status = 'ACTIVE'
                    AND u.role = 'USER'
          AND u.nickname IS NOT NULL
                    AND up.is_completed = true
                    AND up.is_matched = false
                    AND EXISTS (
                        SELECT 1 FROM certifications c
                        WHERE c.user_id = u.id
                            AND c.semester = :semester
                            AND c.certification_status = 'APPROVED'
                            AND (c.expires_at IS NULL OR c.expires_at > :recommendedAt)
                    )
            )
        )
    )
    """, nativeQuery = true)
    int recommendCandidateIfAvailable(
            @Param("matchRequestId") Long matchRequestId,
            @Param("userId") Long userId,
            @Param("semester") String semester,
            @Param("recommendedAt") LocalDateTime recommendedAt,
            @Param("replenished") boolean replenished
    );

    // 오늘 발급한 카드는 모두 자리를 차지하며, 최초 카드의 빠른 종료만 자리를 돌려준다.
    @Query(value = """
        WITH recommendations AS (
            SELECT user_low_recommended_at AS recommended_at, user_low_replenished AS replenished,
                   closed_at, close_reason
            FROM match_requests
            WHERE user_low_id = :userId
              AND user_low_recommended_at >= :startOfToday AND user_low_recommended_at < :startOfTomorrow
            UNION ALL
            SELECT user_high_recommended_at, user_high_replenished, closed_at, close_reason
            FROM match_requests
            WHERE user_high_id = :userId
              AND user_high_recommended_at >= :startOfToday AND user_high_recommended_at < :startOfTomorrow
        )
        SELECT CASE WHEN COUNT(*) FILTER (WHERE replenished IS NOT TRUE) = 0 THEN 0
                    ELSE GREATEST(0, :targetCount - COUNT(*) + COUNT(*) FILTER (
                        WHERE replenished IS NOT TRUE
                          AND close_reason IS DISTINCT FROM 'BLOCKED'
                          AND closed_at BETWEEN recommended_at AND recommended_at + INTERVAL '30' MINUTE
                    ))
               END
        FROM recommendations
        """, nativeQuery = true)
    int countReplenishableSlots(
            @Param("userId") Long userId,
            @Param("startOfToday") LocalDateTime startOfToday,
            @Param("startOfTomorrow") LocalDateTime startOfTomorrow,
            @Param("targetCount") int targetCount
    );

    // 후보자를 저장하는 쿼리
    // 중복 여부를 확인하며 넣고 실패 시 0을 성공 시 1을 반환
    // 이 쿼리를 통해 한명이 실패해도 예외를 발생시키지 않고
    // 다음 후보자로 넘어갈 수 있음
    @Modifying
    @Query(value = """
    INSERT INTO match_requests (
        user_low_id,
        user_high_id,
        user_low_preferences_id,
        user_high_preferences_id,
        match_percentage,
        user_low_status,
        user_high_status,
        created_at
    )
    VALUES (
        :userLowId,
        :userHighId,
        :userLowPreferencesId,
        :userHighPreferencesId,
        :matchPercentage,
        'NONE',
        'NONE',
        CURRENT_TIMESTAMP
    )
    ON CONFLICT (user_low_id, user_high_id, active_pair)
    DO NOTHING
    """, nativeQuery = true)
    int insertCandidateIfAbsent(
            @Param("userLowId") Long userLowId,
            @Param("userHighId") Long userHighId,
            @Param("userLowPreferencesId") Long userLowPreferencesId,
            @Param("userHighPreferencesId") Long userHighPreferencesId,
            @Param("matchPercentage") Double matchPercentage
    );

    // 후보자 여러 명을 한 번의 INSERT로 저장하는 쿼리
    // 같은 인덱스의 배열 원소끼리 한 행을 이룸(unnest로 펼쳐서 저장)
    // 이미 존재하는 쌍은 ON CONFLICT로 건너뛰며, 실제로 저장된 행 수를 반환
    @Modifying
    @Query(value = """
    INSERT INTO match_requests (
        user_low_id,
        user_high_id,
        user_low_preferences_id,
        user_high_preferences_id,
        match_percentage,
        user_low_status,
        user_high_status,
        created_at
    )
    SELECT
        t.user_low_id,
        t.user_high_id,
        t.user_low_preferences_id,
        t.user_high_preferences_id,
        t.match_percentage,
        'NONE',
        'NONE',
        :createdAt
    FROM unnest(
        CAST(:userLowIds AS bigint[]),
        CAST(:userHighIds AS bigint[]),
        CAST(:userLowPreferencesIds AS bigint[]),
        CAST(:userHighPreferencesIds AS bigint[]),
        CAST(:matchPercentages AS double precision[])
    ) AS t(user_low_id, user_high_id, user_low_preferences_id, user_high_preferences_id, match_percentage)
    ON CONFLICT (user_low_id, user_high_id, active_pair)
    DO NOTHING
    """, nativeQuery = true)
    int insertCandidatesIfAbsent(
            @Param("userLowIds") Long[] userLowIds,
            @Param("userHighIds") Long[] userHighIds,
            @Param("userLowPreferencesIds") Long[] userLowPreferencesIds,
            @Param("userHighPreferencesIds") Long[] userHighPreferencesIds,
            @Param("matchPercentages") Double[] matchPercentages,
            @Param("createdAt") LocalDateTime createdAt
    );

    // match 알고리즘 실행 이전
    // 사용자에게 추천되지 않은 후보자들을 검색
    // 매칭 점수가 높은 순대로 검색
    @Query("""
        SELECT mr
        FROM MatchRequests mr
        WHERE (
            mr.userLow.id = :userId
            AND mr.userHigh.id NOT IN (:excludedUserIds)
            AND mr.userLowStatus = MatchStatus.NONE
            AND mr.userHighStatus IN (
                MatchStatus.NONE,
                MatchStatus.RECOMMENDED
            )
            AND mr.userHigh.status = UserStatus.ACTIVE
            AND mr.userHigh.role = UserRole.USER
            AND mr.userHighPreferences.isCompleted = true
            AND mr.userHighPreferences.isMatched = false
            AND 3 = (select count(h) from ConsentHistory h
                where h.userId = mr.userHigh.id and h.scopeKey = :semester
                and h.consentType in (com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION,
                    com.irummate.domain.privacy.entity.ConsentType.SURVEY_COLLECTION,
                    com.irummate.domain.privacy.entity.ConsentType.MATCH_PROFILE_PROVISION)
                and h.action = com.irummate.domain.privacy.entity.ConsentChoice.Action.AGREE and h.documentVersion = '1.0'
                and h.id = (select max(x.id) from ConsentHistory x where x.userId = h.userId
                        and x.scopeKey = h.scopeKey and x.consentType = h.consentType))
            AND EXISTS (
                SELECT c.id FROM Certification c
                WHERE c.user.id = mr.userHigh.id
                    AND c.semester = :semester
                    AND c.certificationStatus = CertificationStatus.APPROVED
                    AND (c.expiresAt IS NULL OR c.expiresAt > :now)
            )
        )
        OR (
            mr.userHigh.id = :userId
            AND mr.userLow.id NOT IN (:excludedUserIds)
            AND mr.userHighStatus = MatchStatus.NONE
            AND mr.userLowStatus IN (
                MatchStatus.NONE,
                MatchStatus.RECOMMENDED
            )
            AND mr.userLow.status = UserStatus.ACTIVE
            AND mr.userLow.role = UserRole.USER
            AND mr.userLowPreferences.isCompleted = true
            AND mr.userLowPreferences.isMatched = false
            AND 3 = (select count(h) from ConsentHistory h
                where h.userId = mr.userLow.id and h.scopeKey = :semester
                and h.consentType in (com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION,
                    com.irummate.domain.privacy.entity.ConsentType.SURVEY_COLLECTION,
                    com.irummate.domain.privacy.entity.ConsentType.MATCH_PROFILE_PROVISION)
                and h.action = com.irummate.domain.privacy.entity.ConsentChoice.Action.AGREE and h.documentVersion = '1.0'
                and h.id = (select max(x.id) from ConsentHistory x where x.userId = h.userId
                        and x.scopeKey = h.scopeKey and x.consentType = h.consentType))
            AND EXISTS (
                SELECT c.id FROM Certification c
                WHERE c.user.id = mr.userLow.id
                    AND c.semester = :semester
                    AND c.certificationStatus = CertificationStatus.APPROVED
                    AND (c.expiresAt IS NULL OR c.expiresAt > :now)
            )
        )
        ORDER BY mr.matchPercentage DESC
    """)
    List<MatchRequests> findAvailableCandidates(
            @Param("userId") Long userId,
            @Param("semester") String semester,
            @Param("now") LocalDateTime now,
            @Param("excludedUserIds") List<Long> excludedUserIds,
            Pageable pageable
    );

    @Query(value = """
            SELECT COALESCE(SUM(CASE WHEN mr.user_low_status = 'HEART' THEN 1 ELSE 0 END), 0)
                 + COALESCE(SUM(CASE WHEN mr.user_high_status = 'HEART' THEN 1 ELSE 0 END), 0)
            FROM match_requests mr
            JOIN users ul ON ul.id = mr.user_low_id
            JOIN users uh ON uh.id = mr.user_high_id
            WHERE ul.role = 'USER'
              AND ul.status = 'ACTIVE'
              AND uh.role = 'USER'
              AND uh.status = 'ACTIVE'
            """, nativeQuery = true)
    long countHeartSent();

    @Query(value = """
            SELECT COUNT(*)
            FROM match_requests mr
            JOIN users ul ON ul.id = mr.user_low_id
            JOIN users uh ON uh.id = mr.user_high_id
            WHERE mr.user_low_status = 'HEART'
              AND mr.user_high_status = 'HEART'
              AND ul.role = 'USER'
              AND ul.status = 'ACTIVE'
              AND uh.role = 'USER'
              AND uh.status = 'ACTIVE'
            """, nativeQuery = true)
    long countHeartMatched();

    @Query(value = """
            SELECT COUNT(*)
            FROM match_requests mr
            JOIN users ul ON ul.id = mr.user_low_id
            JOIN users uh ON uh.id = mr.user_high_id
            WHERE (
                    (mr.user_low_status = 'FINAL_CONFIRMED' AND mr.user_high_status = 'HEART')
                 OR (mr.user_high_status = 'FINAL_CONFIRMED' AND mr.user_low_status = 'HEART')
            )
              AND ul.role = 'USER'
              AND ul.status = 'ACTIVE'
              AND uh.role = 'USER'
              AND uh.status = 'ACTIVE'
            """, nativeQuery = true)
    long countConfirmPending();

    @Query(value = """
            SELECT COUNT(*)
            FROM match_requests mr
            JOIN users ul ON ul.id = mr.user_low_id
            JOIN users uh ON uh.id = mr.user_high_id
            WHERE mr.user_low_status = 'FINAL_CONFIRMED'
              AND mr.user_high_status = 'FINAL_CONFIRMED'
              AND ul.role = 'USER'
              AND ul.status = 'ACTIVE'
              AND uh.role = 'USER'
              AND uh.status = 'ACTIVE'
            """, nativeQuery = true)
    long countFinalConfirmed();

    @Query(value = """
            SELECT COUNT(*)
            FROM match_requests mr
            JOIN users ul ON ul.id = mr.user_low_id
            JOIN users uh ON uh.id = mr.user_high_id
            WHERE (mr.user_low_status = 'CLOSED' OR mr.user_high_status = 'CLOSED')
              AND ul.role = 'USER'
              AND ul.status = 'ACTIVE'
              AND uh.role = 'USER'
              AND uh.status = 'ACTIVE'
            """, nativeQuery = true)
    long countClosed();

    @Query("""
            SELECT COUNT(mr)
            FROM MatchRequests mr
            WHERE (mr.userLow.id = :userId AND mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.HEART)
               OR (mr.userHigh.id = :userId AND mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.HEART)
            """)
    long countHeartSentByUserId(@Param("userId") Long userId);

    @Query("""
            SELECT COUNT(mr)
            FROM MatchRequests mr
            WHERE (mr.userLow.id = :userId AND mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.HEART)
               OR (mr.userHigh.id = :userId AND mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.HEART)
            """)
    long countHeartReceivedByUserId(@Param("userId") Long userId);

    @Query("""
            SELECT COUNT(mr)
            FROM MatchRequests mr
            WHERE mr.activePair = true AND (mr.userLow.id = :userId OR mr.userHigh.id = :userId)
              AND mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.HEART
              AND mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.HEART
            """)
    long countHeartMatchedByUserId(@Param("userId") Long userId);

    @Query("""
            SELECT COUNT(mr) > 0
            FROM MatchRequests mr
            WHERE mr.activePair = true AND (mr.userLow.id = :userId OR mr.userHigh.id = :userId)
              AND mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.FINAL_CONFIRMED
              AND mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.FINAL_CONFIRMED
            """)
    boolean existsFinalConfirmedByUserId(@Param("userId") Long userId);

    // 자기 자신이 포함된 match를 조회
    // 단, 내가 아직 추천받지 않았거나(NONE) 내가 거절한(REJECTED) match는 조회 대상에서 제외
    // (상대방이 거절한 것은 포함)
    // 현재 노출 가능한 MatchRequest와
    // 오늘 사용자에게 추천됐던 모든 MatchRequest를 조회
    // 최종 확정된 탈퇴자는 상세 정보·설문이 삭제되어도 확정 이력만 조회한다.
    @Query("""
    SELECT DISTINCT mr
    FROM MatchRequests mr
    JOIN FETCH mr.userLow ul
    LEFT JOIN FETCH ul.userDetails lowDetails
    LEFT JOIN FETCH ul.userPreferences lowPreferences
    JOIN FETCH mr.userHigh uh
    LEFT JOIN FETCH uh.userDetails highDetails
    LEFT JOIN FETCH uh.userPreferences highPreferences
    WHERE mr.activePair = true AND ((
        mr.userLow.id = :userId
        AND mr.userHigh.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
        AND mr.userHigh.role = com.irummate.domain.user.entity.UserRole.USER
        AND lowDetails.userId IS NOT NULL AND lowPreferences.userId IS NOT NULL
        AND highDetails.userId IS NOT NULL AND highPreferences.userId IS NOT NULL
        AND (
            (
                mr.userLowStatus <> com.irummate.domain.matching.entity.MatchStatus.CLOSED
                AND mr.userHighStatus <> com.irummate.domain.matching.entity.MatchStatus.CLOSED
                AND (
                    mr.userLowStatus NOT IN (
                        com.irummate.domain.matching.entity.MatchStatus.NONE,
                        com.irummate.domain.matching.entity.MatchStatus.REJECTED
                    )
                    OR (
                        mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.NONE
                        AND mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.HEART
                    )
                )
            )
            OR (
                mr.userLowRecommendedAt >= :startOfToday
                AND mr.userLowRecommendedAt < :startOfTomorrow
            )
        )
    )
    OR (
        mr.userHigh.id = :userId
        AND mr.userLow.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
        AND mr.userLow.role = com.irummate.domain.user.entity.UserRole.USER
        AND lowDetails.userId IS NOT NULL AND lowPreferences.userId IS NOT NULL
        AND highDetails.userId IS NOT NULL AND highPreferences.userId IS NOT NULL
        AND (
            (
                mr.userLowStatus <> com.irummate.domain.matching.entity.MatchStatus.CLOSED
                AND mr.userHighStatus <> com.irummate.domain.matching.entity.MatchStatus.CLOSED
                AND (
                    mr.userHighStatus NOT IN (
                        com.irummate.domain.matching.entity.MatchStatus.NONE,
                        com.irummate.domain.matching.entity.MatchStatus.REJECTED
                    )
                    OR (
                        mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.NONE
                        AND mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.HEART
                    )
                )
            )
            OR (
                mr.userHighRecommendedAt >= :startOfToday
                AND mr.userHighRecommendedAt < :startOfTomorrow
            )
        )
    )
    OR (
        mr.userLowStatus = com.irummate.domain.matching.entity.MatchStatus.FINAL_CONFIRMED
        AND mr.userHighStatus = com.irummate.domain.matching.entity.MatchStatus.FINAL_CONFIRMED
        AND (
            (ul.id = :userId AND uh.status IN (com.irummate.domain.user.entity.UserStatus.ACTIVE, com.irummate.domain.user.entity.UserStatus.WITHDRAWN)
                AND uh.role = com.irummate.domain.user.entity.UserRole.USER
                AND lowDetails.userId IS NOT NULL)
            OR
            (uh.id = :userId AND ul.status IN (com.irummate.domain.user.entity.UserStatus.ACTIVE, com.irummate.domain.user.entity.UserStatus.WITHDRAWN)
                AND ul.role = com.irummate.domain.user.entity.UserRole.USER
                AND highDetails.userId IS NOT NULL)
        )
    )
    )
    ORDER BY mr.matchPercentage DESC
    """)
    List<MatchRequests> findAllVisibleByUserId(
            @Param("userId") Long userId,
            @Param("startOfToday") LocalDateTime startOfToday,
            @Param("startOfTomorrow") LocalDateTime startOfTomorrow
    );

    // 최종 매칭 확정 시 확정한 두 사용자의 다른 매칭들을 한 번에 종료하는 쿼리
    // 최종 확정된 MatchRequest는 제외하며, 각 행에서 두 사용자 쪽 상태만 CLOSED로 변경
    // (두 사용자가 함께 들어 있는 행은 유니크 제약상 확정 행뿐이므로, 대상 행에는 한 명만 들어 있음)
    // 대상 행을 서브쿼리에서 match_request_id 오름차순으로 먼저 잠근 뒤 변경
    // → 모든 확정 처리가 같은 순서로 잠그므로 동시에 확정해도 데드락이 생기지 않음
    // → 두 사용자의 행을 한 쿼리에 모아야 전체 잠금 순서가 정렬됨(사용자별 쿼리 2개면 순서가 깨짐)
    // 잠긴 행은 기다림(SKIP LOCKED 아님): 확정 시에는 다른 요청을 빠짐없이 닫아야 함
    @Modifying(flushAutomatically = true)
    @Query(value = """
    UPDATE match_requests mr
    SET
        closed_at = CASE
            WHEN mr.user_low_status IN ('CLOSED', 'REJECTED') OR mr.user_high_status IN ('CLOSED', 'REJECTED')
            THEN mr.closed_at
            ELSE :closedAt
        END,
        user_low_status = CASE
            WHEN mr.user_low_id IN (:userId1, :userId2)
            THEN 'CLOSED'
            ELSE mr.user_low_status
        END,
        user_high_status = CASE
            WHEN mr.user_high_id IN (:userId1, :userId2)
            THEN 'CLOSED'
            ELSE mr.user_high_status
        END
    WHERE mr.match_request_id IN (
        SELECT target.match_request_id
        FROM match_requests target
        WHERE target.active_pair = true AND target.match_request_id <> :confirmedMatchRequestId
          AND (
              (target.user_low_id IN (:userId1, :userId2) AND target.user_low_status <> 'CLOSED')
              OR
              (target.user_high_id IN (:userId1, :userId2) AND target.user_high_status <> 'CLOSED')
          )
        ORDER BY target.match_request_id
        FOR NO KEY UPDATE
    )
    """, nativeQuery = true)
    int closeOtherMatchRequestsForUsers(
            @Param("userId1") Long userId1,
            @Param("userId2") Long userId2,
            @Param("confirmedMatchRequestId") Long confirmedMatchRequestId,
            @Param("closedAt") LocalDateTime closedAt
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
    SELECT mr
    FROM MatchRequests mr
    WHERE mr.activePair = true AND mr.userLow.id = LEAST(:userId1, :userId2)
    AND mr.userHigh.id = GREATEST(:userId1, :userId2)
    """)
    Optional<MatchRequests> findByIds(
            @Param("userId1") Long userId1,
            @Param("userId2") Long userId2
    );

    @Query("""
    SELECT mr
    FROM MatchRequests mr
    WHERE mr.activePair = true AND mr.userLow.id = LEAST(:userId1, :userId2)
    AND mr.userHigh.id = GREATEST(:userId1, :userId2)
    """)
    Optional<MatchRequests> findByIdsWithoutLock(
            @Param("userId1") Long userId1,
            @Param("userId2") Long userId2
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT mr FROM MatchRequests mr WHERE mr.id = :id")
    Optional<MatchRequests> findByIdForUpdate(@Param("id") Long id);

    // 정지 등의 사유로 해당 사용자의 진행 중인 매칭들을 종료하는 쿼리
    // 양쪽 모두 최종 확정된 MatchRequest는 제외하며 사용자의 상태만 CLOSED로 변경
    // 이미 CLOSED인 상태는 제외하고 하나의 update 쿼리로 처리
    // 대상 행을 서브쿼리에서 match_request_id 오름차순으로 먼저 잠근 뒤 변경
    // (확정 처리의 closeOtherMatchRequestsForUsers와 같은 잠금 순서)
    @Modifying(flushAutomatically = true)
    @Query(value = """
    UPDATE match_requests mr
    SET
        closed_at = CASE
            WHEN mr.user_low_status IN ('CLOSED', 'REJECTED') OR mr.user_high_status IN ('CLOSED', 'REJECTED')
            THEN mr.closed_at
            ELSE :closedAt
        END,
        user_low_status = CASE
            WHEN mr.user_low_id = :userId
            THEN 'CLOSED'
            ELSE mr.user_low_status
        END,
        user_high_status = CASE
            WHEN mr.user_high_id = :userId
            THEN 'CLOSED'
            ELSE mr.user_high_status
        END
    WHERE mr.match_request_id IN (
        SELECT target.match_request_id
        FROM match_requests target
        WHERE target.active_pair = true AND NOT (
              target.user_low_status = 'FINAL_CONFIRMED'
              AND target.user_high_status = 'FINAL_CONFIRMED'
          )
          AND (
              (target.user_low_id = :userId AND target.user_low_status <> 'CLOSED')
              OR
              (target.user_high_id = :userId AND target.user_high_status <> 'CLOSED')
          )
        ORDER BY target.match_request_id
        FOR NO KEY UPDATE
    )
    """, nativeQuery = true)
    int closeUnconfirmedMatchRequestsForUser(@Param("userId") Long userId, @Param("closedAt") LocalDateTime closedAt);
}
