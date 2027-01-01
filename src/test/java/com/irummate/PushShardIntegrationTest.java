package com.irummate;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.notification.dto.PushDeviceRequest;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.entity.PushPlatform;
import com.irummate.domain.notification.repository.PushDeviceRepository;
import com.irummate.domain.notification.repository.PushJobRepository;
import com.irummate.domain.notification.repository.PushShardRepository;
import com.irummate.domain.notification.repository.TopicSubscriptionRepository;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.global.security.AccessTokenAuthenticationService.AuthenticatedAccessToken;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class PushShardIntegrationTest extends SecurityIntegrationSupport {
    @Autowired TransactionTemplate tx;
    @Autowired PushShardRepository shards;
    @Autowired PushDeviceRepository devices;
    @Autowired TopicSubscriptionRepository subscriptions;
    @Autowired PushJobRepository jobs;
    @Autowired NotificationService notifications;

    @Test
    void concurrentRegistrationIsBoundedAndVacancyWaitsForUnsubscribe() throws Exception {
        jdbc.execute("TRUNCATE push_topic_subscriptions, push_devices, push_shards RESTART IDENTITY CASCADE");
        var ids = new ArrayList<UUID>();
        var futures = new ArrayList<Future<Long>>();
        try (var executor = Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 6; i++) {
                UUID id = UUID.randomUUID();
                ids.add(id);
                futures.add(executor.submit(() -> register(id, "token-" + id)));
            }
            for (var future : futures) future.get();
        }
        assertThat(jdbc.queryForList("SELECT count(*) FROM push_devices GROUP BY shard_id", Long.class))
                .containsExactlyInAnyOrder(2L, 2L, 2L);
        UUID id = ids.getFirst();
        long shard = jdbc.queryForObject("SELECT shard_id FROM push_devices WHERE installation_id = ?", Long.class, id);
        assertThat(register(id, "rotated-" + id)).isEqualTo(shard);
        devices.disable(session(), id);

        // 이전 토큰 해제가 확인되기 전에는 새 기기에 같은 자리를 주지 않는다.
        long overflow = register(UUID.randomUUID(), "overflow");
        assertThat(overflow).isNotEqualTo(shard);
        jdbc.update("UPDATE push_topic_subscriptions SET subscribed = false WHERE installation_id = ?", id);
        assertThat(subscriptions.deleteDetachedTokens(100)).isEqualTo(4);
        assertThat(register(UUID.randomUUID(), "reuse")).isEqualTo(shard);
    }

    @Test
    void topicReadinessIsIndependentAndOnlyAffectedShardFallsBack() {
        jdbc.execute("TRUNCATE push_topic_subscriptions, push_devices, push_shards RESTART IDENTITY CASCADE");
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), third = UUID.randomUUID();
        long shard = register(first, "first");
        register(second, "second");
        long otherShard = register(third, "third");
        jdbc.update("UPDATE push_topic_subscriptions SET subscribed = true");
        jdbc.update("UPDATE push_topic_subscriptions SET subscribed = NULL WHERE fcm_token = 'first' AND topic = ?",
                "service-announcements-" + shard);
        assertThat(subscriptions.hasOutstandingChanges("service-announcements-" + shard)).isTrue();
        assertThat(subscriptions.hasOutstandingChanges("dorm-notices-" + shard)).isFalse();
        assertThat(subscriptions.hasOutstandingChanges("service-announcements-" + otherShard)).isFalse();

        notifications.publishDormNotice("99", "dorm notice");
        // 부모 테스트 컨텍스트는 푸시 비활성화이므로 직접 저장소의 샤드 발행을 검증한다.
        var event = new NotificationEvent(NotificationCategory.DORM_NOTICE,
                "DORM_NOTICE_NEW", "99", "새 기숙사 공지", "dorm notice", "NOTIFICATIONS", null);
        jobs.enqueueTopics(event);
        assertThat(jdbc.queryForList("SELECT topic FROM push_jobs WHERE event_key = ?", String.class, event.key()))
                .containsExactlyInAnyOrder("dorm-notices-" + shard, "dorm-notices-" + otherShard);

        jdbc.update("UPDATE push_topic_subscriptions SET subscribed = NULL WHERE fcm_token = 'first' AND topic = ?",
                "dorm-notices-" + shard);
        jdbc.update("UPDATE push_jobs SET created_at = CURRENT_TIMESTAMP - INTERVAL '31 seconds' WHERE event_key = ?", event.key());
        UUID lease = UUID.randomUUID();
        var claimed = jobs.claim(lease, 50);
        var job = claimed.stream().filter(j -> ("dorm-notices-" + shard).equals(j.topic())).findFirst().orElseThrow();
        assertThat(jobs.fallbackTopic(job.id(), lease)).isTrue();
        assertThat(jdbc.queryForList("SELECT installation_id FROM push_jobs WHERE event_key = ? AND topic IS NULL",
                UUID.class, event.key())).containsExactlyInAnyOrder(first, second);
        assertThat(jobs.fallbackTopic(job.id(), lease)).isFalse();
    }

    @Test
    void withdrawalRedactsInboxAndClaimedPushWithoutChangingOtherTargetsOrDeliveryState() {
        register(UUID.randomUUID(), "withdrawal-redaction-device");
        String target = UUID.randomUUID().toString();
        String otherTarget = UUID.randomUUID().toString();
        var event = new NotificationEvent(NotificationCategory.RECRUITMENT,
                "RECRUITMENT_ACTIVITY_UPDATED", "withdrawal-test", "event title", "original body", "RECRUITMENT", target);
        var other = new NotificationEvent(NotificationCategory.RECRUITMENT,
                "RECRUITMENT_ACTIVITY_UPDATED", "other-test", "event title", "original body", "RECRUITMENT", otherTarget);
        for (var item : List.of(event, other)) {
            notifications.publish(item, List.of(ALICE));
            long id = jdbc.queryForObject("SELECT id FROM notifications WHERE event_key = ?", Long.class, item.key());
            jobs.enqueueDevices(item, List.of(ALICE), List.of(id));
        }
        assertThat(jdbc.queryForObject("SELECT payload ->> 'body' FROM push_jobs WHERE event_key = ?", String.class, event.key()))
                .doesNotContain("original body");
        // 이전 버전에서 원문을 저장한 작업도 탈퇴 시 정리되는지 확인한다.
        jdbc.update("UPDATE push_jobs SET payload = jsonb_set(payload, '{body}', to_jsonb('original body'::text)) WHERE event_key IN (?, ?)",
                event.key(), other.key());
        jdbc.update("UPDATE notifications SET read_at = CURRENT_TIMESTAMP WHERE event_key = ?", event.key());
        UUID lease = UUID.randomUUID();
        long jobId = jdbc.queryForObject("SELECT id FROM push_jobs WHERE event_key = ?", Long.class, event.key());
        var claimed = jobs.claim(lease, 50).stream().filter(job -> job.id() == jobId).findFirst().orElseThrow();
        assertThat(claimed.payload()).contains("original body");

        tx.executeWithoutResult(status -> {
            notifications.redactRecruitmentContent(BOB, List.of(target), "removed");
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT body FROM notifications WHERE event_key = ?", String.class, event.key()))
                .isEqualTo("original body");
        assertThat(jdbc.queryForObject("SELECT payload ->> 'body' FROM push_jobs WHERE id = ?", String.class, jobId))
                .isEqualTo("original body");

        tx.executeWithoutResult(status -> notifications.redactRecruitmentContent(BOB, List.of(target), "removed"));

        assertThat(jdbc.queryForObject("SELECT body FROM notifications WHERE event_key = ?", String.class, event.key()))
                .isEqualTo("removed");
        assertThat(jdbc.queryForObject("SELECT read_at IS NOT NULL FROM notifications WHERE event_key = ?", Boolean.class, event.key()))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT title FROM notifications WHERE event_key = ?", String.class, event.key()))
                .isEqualTo("event title");
        assertThat(jdbc.queryForObject("SELECT status FROM push_jobs WHERE id = ?", String.class, jobId))
                .isEqualTo("PROCESSING");
        assertThat(jobs.eligibleDevices(List.of(jobId), lease).get(jobId).payload()).contains("removed").doesNotContain("original body");
        assertThat(jdbc.queryForObject("SELECT body FROM notifications WHERE event_key = ?", String.class, other.key()))
                .isEqualTo("original body");
        assertThat(jdbc.queryForObject("SELECT payload ->> 'body' FROM push_jobs WHERE event_key = ?", String.class, other.key()))
                .isEqualTo("original body");
    }

    private long register(UUID id, String token) {
        return tx.execute(status -> {
            long shard = shards.allocate(id, 2);
            assertThat(devices.register(session(), id, new PushDeviceRequest(token, PushPlatform.ANDROID), shard)).isTrue();
            subscriptions.track(token, id, shard);
            return shard;
        });
    }

    private AuthenticatedAccessToken session() {
        return new AuthenticatedAccessToken(ALICE, UserRole.USER, aliceSession, Instant.now().plusSeconds(60), OnboardingStage.COMPLETE);
    }
}
