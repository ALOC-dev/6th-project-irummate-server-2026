package com.irummate.domain.notification.repository;

import com.irummate.domain.notification.entity.PushJob.DisplayText;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.entity.PushJobStatus;
import com.irummate.domain.notification.service.NotificationEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class PushJobRepository {
    private static final String ALLOWS_PUSH = """
            NOT COALESCE(p.paused, false) AND COALESCE(CASE %s
                WHEN 'MATCHING' THEN p.matching WHEN 'MATE' THEN p.mate WHEN 'CHAT' THEN p.chat
                WHEN 'DORM_NOTICE' THEN p.dorm_notice WHEN 'CERTIFICATION' THEN p.certification
                WHEN 'RECRUITMENT' THEN p.recruitment WHEN 'ADMIN_NOTICE' THEN p.admin_notice
            END, true)
            """;
    private static final String PAYLOAD = """
            jsonb_build_object('title', CAST(:title AS text), 'body', CAST(:body AS text),
                'data', jsonb_strip_nulls(jsonb_build_object('type', CAST(:type AS text),
                    'targetType', CAST(:targetType AS text), 'targetId', CAST(:targetId AS text))))
            """;

    private final JdbcClient jdbc;

    // 이미 발송된 작업을 포함해 저장된 본문만 변경하고 발송 이력과 lease는 보존한다.
    public int redactRecruitmentBodies(Collection<String> targetIds, String replacement) {
        return jdbc.sql("""
                UPDATE push_jobs j
                SET payload = jsonb_set(j.payload, '{body}', to_jsonb(CAST(:replacement AS text)))
                FROM notifications n
                WHERE j.notification_id = n.id AND j.category = 'RECRUITMENT'
                  AND n.category = 'RECRUITMENT' AND n.target_type = 'RECRUITMENT'
                  AND n.target_id IN (:targetIds) AND j.payload ->> 'body' IS DISTINCT FROM :replacement
                """).param("targetIds", targetIds).param("replacement", replacement).update();
    }

    public void enqueueDevices(NotificationEvent event, Collection<Long> recipients, List<Long> inboxIds) {
        boolean chat = event.category() == NotificationCategory.CHAT;
        String inboxId = chat ? "NULL" : "n.id";
        String inboxJoin = chat ? "" : "JOIN notifications n ON n.recipient_id = u.id AND n.id IN (:inboxIds)";
        // 이 분야의 푸시를 켠 수신자의 기기만 일괄 등록한다.
        var query = payloadQuery(jdbc.sql("""
                INSERT INTO push_jobs (installation_id, recipient_id, login_session_id, notification_id,
                    category, event_key, payload, expires_at)
                SELECT d.installation_id, u.id, s.id, %s, :category, :eventKey, %s,
                    COALESCE(:pushExpiresAt, CURRENT_TIMESTAMP + CASE WHEN :category = 'CHAT'
                        THEN INTERVAL '15 minutes' ELSE INTERVAL '1 day' END)
                FROM push_devices d
                JOIN login_sessions s ON s.id = d.login_session_id
                JOIN users u ON u.id = s.user_id
                LEFT JOIN notification_preferences p ON p.user_id = u.id
                %s
                WHERE u.id IN (:recipients) AND u.status = 'ACTIVE'
                  AND d.disabled_at IS NULL AND s.revoked_at IS NULL
                  AND s.expires_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')
                  AND %s
                ON CONFLICT (installation_id, recipient_id, event_key) DO NOTHING
                """.formatted(inboxId, PAYLOAD, inboxJoin, ALLOWS_PUSH.formatted(":category"))), event)
                .param("recipients", recipients)
                .param("pushExpiresAt", event.pushExpiresAt(), Types.TIMESTAMP_WITH_TIMEZONE);
        if (!chat) {
            query.param("inboxIds", inboxIds);
        }
        query.update();
    }

    public void enqueueTopics(NotificationEvent event) {
        String prefix = switch (event.category()) {
            case ADMIN_NOTICE -> "service-announcements-";
            case DORM_NOTICE -> "dorm-notices-";
            default -> throw new IllegalArgumentException("전체 공지 카테고리가 아닙니다.");
        };
        payloadQuery(jdbc.sql("""
                INSERT INTO push_jobs (topic, category, event_key, payload, expires_at)
                SELECT DISTINCT :prefix || d.shard_id, :category, :eventKey, %s, CURRENT_TIMESTAMP + INTERVAL '1 day'
                FROM push_devices d
                JOIN login_sessions s ON s.id = d.login_session_id
                JOIN users u ON u.id = s.user_id
                JOIN notifications n ON n.recipient_id = u.id AND n.event_key = :eventKey AND n.category = :category
                LEFT JOIN notification_preferences p ON p.user_id = u.id
                WHERE d.shard_id IS NOT NULL AND d.disabled_at IS NULL AND u.status = 'ACTIVE'
                  AND s.revoked_at IS NULL AND s.expires_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')
                  AND %s
                ON CONFLICT (topic, event_key) DO NOTHING
                """.formatted(PAYLOAD, ALLOWS_PUSH.formatted(":category"))), event).param("prefix", prefix).update();
    }

    public boolean renewTopicLease(long id, UUID lease) {
        return jdbc.sql("""
                UPDATE push_jobs SET lease_expires_at = CURRENT_TIMESTAMP + INTERVAL '2 minutes'
                WHERE id = :id AND topic IS NOT NULL AND lease_token = :lease
                  AND lease_expires_at > CURRENT_TIMESTAMP AND expires_at > CURRENT_TIMESTAMP
                """).param("id", id).param("lease", lease).update() > 0;
    }

    public boolean fallbackTopic(long id, UUID lease) {
        // FCM에 아직 한 번도 토픽 발송을 시도하지 않은 작업만 개별 작업으로 전환한다.
        // 전환과 원래 작업 종료를 단일 SQL로 커밋해 중복 발송 및 작업 유실을 방지한다.
        return jdbc.sql("""
                WITH converted AS (
                    UPDATE push_jobs SET status = 'SKIPPED', last_error_code = 'SHARD_DEVICE_FALLBACK',
                        finished_at = CURRENT_TIMESTAMP, lease_token = NULL, lease_expires_at = NULL
                    WHERE id = :id AND lease_token = :lease AND lease_expires_at > CURRENT_TIMESTAMP
                      AND expires_at > CURRENT_TIMESTAMP AND attempt_count = 1
                      AND created_at <= CURRENT_TIMESTAMP - INTERVAL '30 seconds'
                      AND topic IS NOT NULL
                    RETURNING topic, category, event_key, payload, expires_at
                ), queued AS (
                    INSERT INTO push_jobs (installation_id, recipient_id, login_session_id, notification_id,
                        category, event_key, payload, expires_at)
                    SELECT d.installation_id, u.id, s.id, n.id, c.category, c.event_key, c.payload, c.expires_at
                    FROM converted c
                    JOIN push_devices d ON c.topic = CASE c.category
                        WHEN 'ADMIN_NOTICE' THEN 'service-announcements-' || d.shard_id
                        WHEN 'DORM_NOTICE' THEN 'dorm-notices-' || d.shard_id END
                    JOIN login_sessions s ON s.id = d.login_session_id
                    JOIN users u ON u.id = s.user_id
                    JOIN notifications n ON n.recipient_id = u.id AND n.event_key = c.event_key AND n.category = c.category
                    LEFT JOIN notification_preferences p ON p.user_id = u.id
                    WHERE d.disabled_at IS NULL AND u.status = 'ACTIVE' AND s.revoked_at IS NULL
                      AND s.expires_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul') AND %s
                    ON CONFLICT (installation_id, recipient_id, event_key) DO NOTHING
                    RETURNING id
                )
                SELECT EXISTS (SELECT 1 FROM converted)
                """.formatted(ALLOWS_PUSH.formatted("c.category"))).param("id", id).param("lease", lease)
                .query(Boolean.class).single();
    }

    public List<ClaimedJob> claim(UUID lease, int limit) {
        // 선점은 먼저 커밋하고, 만료된 선점은 다음 실행에서 회수한다.
        return jdbc.sql("""
                WITH candidates AS (
                    SELECT id FROM push_jobs
                    WHERE (status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP)
                       OR (status = 'PROCESSING' AND lease_expires_at <= CURRENT_TIMESTAMP)
                    ORDER BY next_attempt_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                UPDATE push_jobs j
                SET status = 'PROCESSING', lease_token = :lease, lease_expires_at = CURRENT_TIMESTAMP + INTERVAL '2 minutes',
                    attempt_count = attempt_count + 1
                FROM candidates c WHERE j.id = c.id
                RETURNING j.id, j.topic, j.payload::text, j.attempt_count, j.expires_at <= CURRENT_TIMESTAMP AS expired
                """).param("lease", lease).param("limit", limit)
                .query((row, index) -> new ClaimedJob(row.getLong("id"), row.getString("topic"),
                        row.getString("payload"), row.getInt("attempt_count"), row.getBoolean("expired"))).list();
    }

    public Map<Long, EligibleDevice> eligibleDevices(Collection<Long> ids, UUID lease) {
        // 발송 직전에 세션, 푸시 설정 및 채팅방 멤버십을 다시 확인한다.
        // 모집 리마인드는 등록 이후 일정·공개 상태·참여 상태가 바뀌었는지도 확인한다.
        return jdbc.sql("""
                SELECT j.id, d.fcm_token, j.payload::text AS payload FROM push_jobs j
                JOIN push_devices d ON d.installation_id = j.installation_id AND d.login_session_id = j.login_session_id
                JOIN login_sessions s ON s.id = j.login_session_id AND s.user_id = j.recipient_id
                JOIN users u ON u.id = s.user_id
                LEFT JOIN notification_preferences p ON p.user_id = u.id
                WHERE j.id IN (:ids) AND j.lease_token = :lease AND j.lease_expires_at > CURRENT_TIMESTAMP
                  AND j.expires_at > CURRENT_TIMESTAMP AND u.status = 'ACTIVE'
                  AND d.disabled_at IS NULL AND s.revoked_at IS NULL
                  AND s.expires_at > (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul')
                  AND CASE WHEN (j.payload #>> '{data,type}') = 'RECRUITMENT_ACTIVITY_REMINDER' THEN EXISTS (
                      SELECT 1 FROM recruitments r
                      JOIN recruitment_participants rp ON rp.recruitment_id = r.id
                      WHERE r.public_id = CAST(j.payload #>> '{data,targetId}' AS uuid)
                        AND r.activity_at = (j.expires_at AT TIME ZONE 'Asia/Seoul')
                        AND r.visibility = 'VISIBLE' AND r.status IN ('OPEN', 'CLOSED')
                        AND rp.user_id = j.recipient_id AND rp.status = 'JOINED'
                  ) ELSE TRUE END
                  AND %s
                  AND (j.category <> 'CHAT' OR EXISTS (
                      SELECT 1 FROM chat_room_members m
                      WHERE m.user_id = j.recipient_id AND m.left_at IS NULL
                        AND m.room_id::text = j.payload #>> '{data,targetId}'
                  ))
                """.formatted(ALLOWS_PUSH.formatted("j.category"))).param("ids", ids).param("lease", lease)
                .query((row, index) -> Map.entry(row.getLong("id"),
                        new EligibleDevice(row.getString("fcm_token"), row.getString("payload")))).list()
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public void finish(long id, UUID lease, PushJobStatus status, String code, int delaySeconds) {
        jdbc.sql("""
                UPDATE push_jobs SET status = :status, last_error_code = :code,
                    next_attempt_at = CURRENT_TIMESTAMP + :delay * INTERVAL '1 second',
                    finished_at = CASE WHEN :status = 'PENDING' THEN NULL ELSE CURRENT_TIMESTAMP END,
                    lease_token = NULL, lease_expires_at = NULL
                WHERE id = :id AND lease_token = :lease
                """).param("id", id).param("lease", lease).param("status", status.name())
                .param("code", code, Types.VARCHAR).param("delay", delaySeconds).update();
    }

    public void deferTopic(long id, UUID lease) {
        jdbc.sql("""
                UPDATE push_jobs SET status = 'PENDING', attempt_count = attempt_count - 1,
                    next_attempt_at = CURRENT_TIMESTAMP + INTERVAL '10 seconds',
                    lease_token = NULL, lease_expires_at = NULL
                WHERE id = :id AND lease_token = :lease
                """).param("id", id).param("lease", lease).update();
    }

    private JdbcClient.StatementSpec payloadQuery(JdbcClient.StatementSpec query, NotificationEvent event) {
        var text = DisplayText.forPush(event.type(), event.title(), event.body());
        return query.param("category", event.category().name()).param("eventKey", event.key())
                .param("title", text.title()).param("body", text.body()).param("type", event.type())
                .param("targetType", event.targetType()).param("targetId", event.targetId(), Types.VARCHAR);
    }

    public record ClaimedJob(long id, String topic, String payload, int attempts, boolean expired) {}
    public record EligibleDevice(String token, String payload) {}
}
