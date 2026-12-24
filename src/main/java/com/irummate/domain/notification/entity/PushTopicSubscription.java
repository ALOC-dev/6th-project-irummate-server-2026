package com.irummate.domain.notification.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "push_topic_subscriptions", indexes = {
        @Index(name = "idx_push_topic_subscriptions_topic", columnList = "topic"),
        @Index(name = "idx_push_topic_subscriptions_shard", columnList = "shard_id")},
        check = @CheckConstraint(name = "chk_push_topic_subscription_target", constraint = """
                (topic = 'service-announcements' AND shard_id IS NULL AND installation_id IS NULL)
                OR (shard_id IS NOT NULL AND installation_id IS NOT NULL
                    AND topic IN ('service-announcements-' || shard_id, 'dorm-notices-' || shard_id))
                """))
@IdClass(PushTopicSubscription.Key.class)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PushTopicSubscription {
    @Id
    @Column(name = "fcm_token", columnDefinition = "text")
    private String fcmToken;

    @Id
    @Column(length = 128)
    private String topic;

    // 기기가 삭제되어도 이전 토픽 구독 해제까지 슬롯을 유지한다.
    @Column(name = "installation_id")
    private UUID installationId;

    @Column(name = "shard_id")
    private Long shardId;

    // null은 마지막 FCM 호출의 적용 여부를 다시 확인해야 한다는 뜻이다.
    private Boolean subscribed;

    @Column(name = "next_attempt_at", nullable = false, columnDefinition = "timestamp with time zone")
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant nextAttemptAt;

    @Column(name = "lease_token")
    private UUID leaseToken;

    @Column(name = "lease_expires_at", columnDefinition = "timestamp with time zone")
    private Instant leaseExpiresAt;

    @Data
    @NoArgsConstructor
    public static class Key implements Serializable {
        private String fcmToken;
        private String topic;
    }
}
