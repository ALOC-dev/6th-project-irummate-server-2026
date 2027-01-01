package com.irummate.domain.notification.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class TopicSubscriptionRepository {
    private static final String JOIN_DEVICES = """
            FROM push_topic_subscriptions t
            LEFT JOIN push_devices d ON d.fcm_token = t.fcm_token
                AND d.shard_id = t.shard_id AND d.installation_id = t.installation_id
            LEFT JOIN login_sessions s ON s.id = d.login_session_id
            LEFT JOIN users u ON u.id = s.user_id
            LEFT JOIN notification_preferences p ON p.user_id = u.id
            """;
    private static final String DESIRED = """
            (d.installation_id IS NOT NULL AND u.status = 'ACTIVE'
                AND s.revoked_at IS NULL AND s.expires_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')
                AND NOT COALESCE(p.paused, false)
                AND CASE WHEN t.topic = 'service-announcements-' || t.shard_id THEN COALESCE(p.admin_notice, true)
                         WHEN t.topic = 'dorm-notices-' || t.shard_id THEN COALESCE(p.dorm_notice, true)
                         ELSE false END)
            """;

    private final JdbcClient jdbc;

    public void track(String token, UUID installationId, long shardId) {
        jdbc.sql("""
                INSERT INTO push_topic_subscriptions (fcm_token, topic, installation_id, shard_id)
                VALUES (:token, 'service-announcements-' || :shardId, :installationId, :shardId),
                       (:token, 'dorm-notices-' || :shardId, :installationId, :shardId)
                ON CONFLICT (fcm_token, topic) DO UPDATE SET installation_id = EXCLUDED.installation_id
                """).param("token", token).param("installationId", installationId).param("shardId", shardId).update();
    }

    public List<Change> claim(UUID lease, int limit) {
        // 기기와 세션, 푸시 설정에서 구독 여부를 계산한다.
        return jdbc.sql("""
                WITH candidates AS (
                    SELECT t.fcm_token, t.topic, %s AS desired
                    %s
                    WHERE t.subscribed IS DISTINCT FROM %s AND t.next_attempt_at <= CURRENT_TIMESTAMP
                      AND (t.lease_expires_at IS NULL OR t.lease_expires_at <= CURRENT_TIMESTAMP)
                    ORDER BY t.next_attempt_at, desired, t.topic, t.fcm_token
                    LIMIT :limit FOR UPDATE OF t SKIP LOCKED
                )
                UPDATE push_topic_subscriptions t SET subscribed = NULL, lease_token = :lease,
                    lease_expires_at = CURRENT_TIMESTAMP + INTERVAL '2 minutes'
                FROM candidates c WHERE t.fcm_token = c.fcm_token AND t.topic = c.topic
                RETURNING t.fcm_token, t.topic, c.desired
                """.formatted(DESIRED, JOIN_DEVICES, DESIRED)).param("lease", lease).param("limit", limit)
                .query((row, index) -> new Change(row.getString("fcm_token"), row.getString("topic"), row.getBoolean("desired"))).list();
    }

    // 해제 완료된 과거 토큰만 정리한다. 일시 중단한 기기는 재구독할 수 있어야 한다.
    public int deleteDetachedTokens(int limit) {
        return jdbc.sql("""
                WITH detached AS (
                    SELECT t.ctid FROM push_topic_subscriptions t
                    WHERE t.subscribed IS FALSE AND t.lease_token IS NULL
                      AND NOT EXISTS (
                          SELECT 1 FROM push_devices d WHERE d.fcm_token = t.fcm_token
                            AND d.installation_id = t.installation_id AND d.shard_id = t.shard_id
                      )
                    LIMIT :limit FOR UPDATE OF t SKIP LOCKED
                )
                DELETE FROM push_topic_subscriptions t USING detached WHERE t.ctid = detached.ctid
                """).param("limit", limit).update();
    }

    public boolean hasOutstandingChanges(String topic) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 %s
                    WHERE t.topic = :topic AND t.subscribed IS DISTINCT FROM %s
                )
                """.formatted(JOIN_DEVICES, DESIRED)).param("topic", topic).query(Boolean.class).single();
    }

    public void finish(String token, String topic, UUID lease, Boolean subscribed) {
        jdbc.sql("""
                UPDATE push_topic_subscriptions SET subscribed = :subscribed, lease_token = NULL, lease_expires_at = NULL,
                    next_attempt_at = CURRENT_TIMESTAMP + :delay * INTERVAL '1 second'
                WHERE fcm_token = :token AND topic = :topic AND lease_token = :lease
                """).param("token", token).param("topic", topic).param("lease", lease).param("subscribed", subscribed, Types.BOOLEAN)
                .param("delay", subscribed == null ? 30 : 0).update();
    }

    public record Change(String token, String topic, boolean subscribe) {}
}
