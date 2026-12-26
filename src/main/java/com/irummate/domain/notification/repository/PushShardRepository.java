package com.irummate.domain.notification.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class PushShardRepository {
    private final JdbcClient jdbc;

    public long allocate(UUID installationId, int capacity) {
        // 기존 그룹 탐색과 신규 그룹 생성을 같은 등록 트랜잭션에서 직렬화한다.
        // 구독/발송 작업에는 이 잠금을 사용하지 않는다.
        jdbc.sql("LOCK TABLE push_shards IN SHARE ROW EXCLUSIVE MODE").update();
        return jdbc.sql("""
                WITH reserved AS (
                    SELECT d.shard_id, d.installation_id FROM push_devices d
                    JOIN login_sessions s ON s.id = d.login_session_id
                    WHERE d.shard_id IS NOT NULL AND d.disabled_at IS NULL AND s.revoked_at IS NULL
                    UNION
                    SELECT shard_id, installation_id FROM push_topic_subscriptions
                    WHERE shard_id IS NOT NULL AND subscribed IS DISTINCT FROM false
                ), occupancy AS (
                    SELECT shard_id, count(*) AS used,
                        bool_or(installation_id = :installationId) AS owns_slot
                    FROM reserved GROUP BY shard_id
                )
                SELECT s.id FROM push_shards s LEFT JOIN occupancy o ON o.shard_id = s.id
                WHERE COALESCE(o.owns_slot, false) OR COALESCE(o.used, 0) < s.capacity
                ORDER BY (COALESCE(o.owns_slot, false) AND EXISTS (
                    SELECT 1 FROM push_devices d WHERE d.installation_id = :installationId AND d.shard_id = s.id
                )) DESC, COALESCE(o.owns_slot, false) DESC, s.id LIMIT 1
                """).param("installationId", installationId).query(Long.class).optional()
                .orElseGet(() -> jdbc.sql("INSERT INTO push_shards (capacity) VALUES (:capacity) RETURNING id")
                        .param("capacity", capacity).query(Long.class).single());
    }
}
