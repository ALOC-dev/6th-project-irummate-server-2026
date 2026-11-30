package com.irummate.domain.admin.repository;

import com.irummate.domain.user.entity.Users;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.repository.Repository;

import java.util.List;

public interface AdminMonitoringRepository extends Repository<Users, Long> {

    @Query(value = """
            SELECT member.id AS "userId",
                   COUNT(*) FILTER (WHERE
                       (member.id = mr.user_low_id AND mr.user_low_status = 'HEART')
                       OR (member.id = mr.user_high_id AND mr.user_high_status = 'HEART')) AS "heartSentCount",
                   COUNT(*) FILTER (WHERE
                       (member.id = mr.user_low_id AND mr.user_high_status = 'HEART')
                       OR (member.id = mr.user_high_id AND mr.user_low_status = 'HEART')) AS "heartReceivedCount",
                   COUNT(*) FILTER (WHERE mr.user_low_status = 'HEART' AND mr.user_high_status = 'HEART')
                       AS "heartMatchedCount",
                   COUNT(*) FILTER (WHERE mr.user_low_status = 'FINAL_CONFIRMED'
                                     AND mr.user_high_status = 'FINAL_CONFIRMED') > 0 AS "finalConfirmed"
            FROM match_requests mr
            JOIN unnest(CAST(:userIds AS bigint[])) member(id) ON member.id IN (mr.user_low_id, mr.user_high_id)
            GROUP BY member.id
            """, nativeQuery = true)
    List<MatchCounts> findMatchCountsForUsers(@Param("userIds") Long[] userIds);

    @Query(value = """
            SELECT member.id AS "userId",
                   COUNT(*) FILTER (WHERE room.status = 'OPEN') AS "openChatRoomCount",
                   COUNT(*) FILTER (WHERE room.status = 'CLOSED') AS "closedChatRoomCount"
            FROM chat_rooms room
            JOIN match_requests mr ON mr.match_request_id = room.match_request_id
            JOIN unnest(CAST(:userIds AS bigint[])) member(id) ON member.id IN (mr.user_low_id, mr.user_high_id)
            GROUP BY member.id
            """, nativeQuery = true)
    List<ChatCounts> findChatCountsForUsers(@Param("userIds") Long[] userIds);

    interface MatchCounts {
        Long getUserId();
        long getHeartSentCount();
        long getHeartReceivedCount();
        long getHeartMatchedCount();
        boolean getFinalConfirmed();
    }

    interface ChatCounts {
        Long getUserId();
        long getOpenChatRoomCount();
        long getClosedChatRoomCount();
    }
}
