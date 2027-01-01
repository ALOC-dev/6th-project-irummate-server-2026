package com.irummate.domain.chat.repository;

import com.irummate.domain.chat.dto.ChatRoomListItemDto;
import com.irummate.domain.chat.entity.ChatRoom;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ChatRoomRepository extends JpaRepository<ChatRoom, Long> {

    String CLOSE_EXPIRED_RECRUITMENT_ROOMS = """
            WITH target AS (
                SELECT id
                FROM chat_rooms
                WHERE type = 'RECRUITMENT' AND status = 'OPEN' AND close_at <= :now
                ORDER BY close_at, id
                LIMIT :batchSize
                FOR UPDATE SKIP LOCKED
            )
            UPDATE chat_rooms room
            SET status = 'CLOSED', closed_at = COALESCE(room.closed_at, :now)
            FROM target
            WHERE room.id = target.id
            """;

    @Modifying
    @Query(value = CLOSE_EXPIRED_RECRUITMENT_ROOMS, nativeQuery = true)
    int closeExpiredRecruitmentRoomsInBatch(@Param("now") LocalDateTime now, @Param("batchSize") int batchSize);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT room FROM ChatRoom room WHERE room.id = :roomId")
    Optional<ChatRoom> findByIdForUpdate(@Param("roomId") Long roomId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT room FROM ChatRoom room WHERE room.recruitment.id = :recruitmentId")
    Optional<ChatRoom> findByRecruitmentIdForUpdate(@Param("recruitmentId") Long recruitmentId);

    // 방이 닫혔어도 남아 있는 멤버십은 탈퇴 처리 대상으로 잠근다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT room FROM ChatRoom room
            WHERE room.type = com.irummate.domain.chat.entity.ChatRoomType.RECRUITMENT
              AND EXISTS (
                  SELECT recruitment.id FROM Recruitments recruitment
                  WHERE recruitment = room.recruitment AND recruitment.activityAt <= :now
              )
              AND EXISTS (
                  SELECT membership.id FROM ChatRoomMember membership
                  WHERE membership.room = room AND membership.user.id = :userId
                    AND membership.leftAt IS NULL
              )
            ORDER BY room.id
            """)
    List<ChatRoom> findStartedRecruitmentRoomsForUpdate(
            @Param("userId") Long userId, @Param("now") LocalDateTime now);

    // 제재된 사용자의 기존 단체방 접근 권한을 모두 제거한다. 매칭 방은 제외한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT room FROM ChatRoom room
            WHERE room.type = com.irummate.domain.chat.entity.ChatRoomType.RECRUITMENT
              AND EXISTS (
                  SELECT membership.id FROM ChatRoomMember membership
                  WHERE membership.room = room AND membership.user.id = :userId
                    AND membership.leftAt IS NULL
              )
            ORDER BY room.id
            """)
    List<ChatRoom> findRecruitmentRoomsForMemberForUpdate(@Param("userId") Long userId);

    long countByStatus(com.irummate.domain.chat.entity.ChatRoomStatus status);

    @Query("""
            SELECT COUNT(cr)
            FROM ChatRoom cr
            JOIN cr.matchRequest mr
            WHERE mr.userLow.role = com.irummate.domain.user.entity.UserRole.USER
              AND mr.userLow.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
              AND mr.userHigh.role = com.irummate.domain.user.entity.UserRole.USER
              AND mr.userHigh.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
            """)
    long countActiveUserRooms();

    @Query("""
            SELECT COUNT(cr)
            FROM ChatRoom cr
            JOIN cr.matchRequest mr
            WHERE cr.status = :status
              AND mr.userLow.role = com.irummate.domain.user.entity.UserRole.USER
              AND mr.userLow.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
              AND mr.userHigh.role = com.irummate.domain.user.entity.UserRole.USER
              AND mr.userHigh.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
            """)
    long countActiveUserRoomsByStatus(@Param("status") com.irummate.domain.chat.entity.ChatRoomStatus status);

    @Query("""
            SELECT COUNT(cr)
            FROM ChatRoom cr
            JOIN cr.matchRequest mr
            WHERE cr.status = :status
              AND (mr.userLow.id = :userId OR mr.userHigh.id = :userId)
            """)
    long countByParticipantIdAndStatus(
            @Param("userId") Long userId,
            @Param("status") com.irummate.domain.chat.entity.ChatRoomStatus status
    );

    // 매칭 요청 하나에 채팅방이 하나만 생성되도록 확인할 때 사용한다.
    Optional<ChatRoom> findByMatchRequest_Id(Long matchRequestId);

    // 현재 멤버의 방과 유형별 목록 정보를 한 번에 조회한다.
    @Query("""
            SELECT new com.irummate.domain.chat.dto.ChatRoomListItemDto(
                cr.id,
                cr.type,
                CASE
                    WHEN lowUser.id = :userId THEN highUser.id
                    ELSE lowUser.id
                END,
                CASE
                    WHEN lowUser.id = :userId THEN highUser.nickname
                    ELSE lowUser.nickname
                END,
                CASE
                    WHEN lowUser.id = :userId THEN highUser.profileImageUrl
                    ELSE lowUser.profileImageUrl
                END,
                cr.status,
                cr.closeAt,
                CASE
                    WHEN lowUser.id = :userId THEN mr.userLowStatus
                    ELSE mr.userHighStatus
                END,
                CASE
                    WHEN lowUser.id = :userId THEN mr.userHighStatus
                    ELSE mr.userLowStatus
                END,
                recruitment.publicId,
                CASE WHEN recruitment.hiddenReason = com.irummate.domain.recruitment.entity.RecruitmentHiddenReason.ADMIN_ACTION
                    THEN '숨겨진 게시글입니다.' ELSE recruitment.title END,
                recruitment.category,
                recruitment.nowParticipants,
                CASE WHEN recruitment.id IS NOT NULL AND EXISTS (
                    SELECT 1 FROM ChatRoomMember participant
                    JOIN UserBlock block ON block.blocked = participant.user
                    WHERE participant.room = cr AND participant.leftAt IS NULL
                      AND block.blocker.id = :userId
                ) THEN true ELSE false END
            )
            FROM ChatRoomMember membership
            JOIN membership.room cr
            LEFT JOIN cr.matchRequest mr
            LEFT JOIN mr.userLow lowUser
            LEFT JOIN mr.userHigh highUser
            LEFT JOIN cr.recruitment recruitment
            WHERE membership.user.id = :userId
              AND membership.leftAt IS NULL
            ORDER BY cr.createdAt DESC
            """)
    List<ChatRoomListItemDto> findRoomListItemsByUserId(@Param("userId") Long userId);

    // 매칭 처리와 계정 탈퇴에서 닫을 MATCH 방만 조회한다.
    @Query("""
            SELECT cr
            FROM ChatRoom cr
            JOIN cr.matchRequest mr
            WHERE cr.type = com.irummate.domain.chat.entity.ChatRoomType.MATCH
              AND (mr.userLow.id = :userId OR mr.userHigh.id = :userId)
            ORDER BY cr.createdAt DESC
            """)
    List<ChatRoom> findMatchRoomsByParticipantId(@Param("userId") Long userId);

}
