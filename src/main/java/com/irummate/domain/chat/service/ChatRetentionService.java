package com.irummate.domain.chat.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class ChatRetentionService {
    private static final int ROOM_BATCH_SIZE = 40;
    private static final int MESSAGE_BATCH_SIZE = 500;

    private final NamedParameterJdbcTemplate jdbc;

    @Transactional
    public PurgeResult purgeBatch(LocalDateTime now) {
        jdbc.getJdbcOperations().execute("SET LOCAL lock_timeout = '1s'");
        Map<String, Object> cutoffs = Map.of(
                "now", now,
                "roomLimit", ROOM_BATCH_SIZE,
                "messageCutoff", now.minusDays(90),
                "roomCutoff", now.minusDays(30)
        );

        // 실제 종료 시각이 없던 방은 파기 정책 적용 시점을 기준으로 종료 후 보유 기간을 부여한다.
        int initialized = jdbc.update("""
                WITH legacy AS (
                    SELECT id FROM chat_rooms
                    WHERE status = 'CLOSED' AND closed_at IS NULL
                    ORDER BY id LIMIT :roomLimit FOR UPDATE SKIP LOCKED
                )
                UPDATE chat_rooms room SET closed_at = :now
                FROM legacy WHERE room.id = legacy.id
                """, cutoffs);

        // 신고에는 항상 방 ID가 기록되지는 않으므로 유형과 신고 당사자의 멤버십을 함께 확인한다.
        var roomIds = jdbc.queryForList("""
                SELECT room.id FROM chat_rooms room
                WHERE (
                    (room.status = 'CLOSED' AND room.closed_at <= :roomCutoff)
                    OR (room.type = 'MATCH' AND EXISTS (
                        SELECT 1 FROM chat_messages message
                        WHERE message.room_id = room.id AND message.created_at <= :messageCutoff
                    ))
                )
                AND NOT EXISTS (
                    SELECT 1 FROM user_reports report
                    JOIN chat_room_members reporter
                      ON reporter.room_id = room.id AND reporter.user_id = report.reporter_id
                    JOIN chat_room_members reported
                      ON reported.room_id = room.id AND reported.user_id = report.reported_id
                    WHERE report.status = 'PENDING'
                      AND ((room.type = 'MATCH' AND report.source_type IN ('CHAT', 'MATCH_CHAT', 'CHAT_ROOM'))
                        OR (room.type = 'RECRUITMENT' AND report.source_type IN ('CHAT', 'GROUP_CHAT', 'RECRUITMENT_CHAT', 'CHAT_ROOM')))
                )
                ORDER BY room.id
                LIMIT :roomLimit FOR UPDATE OF room SKIP LOCKED
                """, cutoffs, Long.class);

        if (roomIds.isEmpty()) {
            return new PurgeResult(initialized, 0, 0);
        }

        Map<String, Object> batch = Map.of(
                "roomIds", roomIds,
                "messageCutoff", now.minusDays(90),
                "roomCutoff", now.minusDays(30),
                "messageLimit", MESSAGE_BATCH_SIZE
        );
        int messages = jdbc.update("""
                WITH expired AS (
                    SELECT message.id FROM chat_messages message
                    JOIN chat_rooms room ON room.id = message.room_id
                    WHERE room.id IN (:roomIds)
                      AND ((room.status = 'CLOSED' AND room.closed_at <= :roomCutoff)
                        OR (room.type = 'MATCH' AND message.created_at <= :messageCutoff))
                    ORDER BY message.id LIMIT :messageLimit
                )
                DELETE FROM chat_messages message USING expired WHERE message.id = expired.id
                """, batch);

        var emptyRooms = jdbc.queryForList("""
                SELECT room.id FROM chat_rooms room
                WHERE room.id IN (:roomIds) AND room.status = 'CLOSED' AND room.closed_at <= :roomCutoff
                  AND NOT EXISTS (SELECT 1 FROM chat_messages message WHERE message.room_id = room.id)
                """, batch, Long.class);
        if (!emptyRooms.isEmpty()) {
            var emptyBatch = Map.of("roomIds", emptyRooms);
            jdbc.update("DELETE FROM chat_room_members WHERE room_id IN (:roomIds)", emptyBatch);
            jdbc.update("DELETE FROM chat_rooms WHERE id IN (:roomIds)", emptyBatch);
        }
        return new PurgeResult(initialized, messages, emptyRooms.size());
    }

    public record PurgeResult(int initializedRooms, int deletedMessages, int deletedRooms) {
        public boolean processedAnything() {
            return initializedRooms != 0 || deletedMessages != 0 || deletedRooms != 0;
        }
    }
}
