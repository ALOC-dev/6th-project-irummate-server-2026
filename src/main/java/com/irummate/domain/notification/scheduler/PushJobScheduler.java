package com.irummate.domain.notification.scheduler;

import com.irummate.global.logging.Operations;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.TopicManagementResponse;
import com.irummate.domain.notification.entity.PushJob.DisplayText;
import com.irummate.domain.notification.entity.PushJob.Payload;
import com.irummate.domain.notification.entity.PushJobStatus;
import com.irummate.domain.notification.repository.PushDeviceRepository;
import com.irummate.domain.notification.repository.PushJobRepository;
import com.irummate.domain.notification.repository.PushJobRepository.ClaimedJob;
import com.irummate.domain.notification.repository.TopicSubscriptionRepository;
import com.irummate.domain.notification.repository.TopicSubscriptionRepository.Change;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "notification.push.enabled", havingValue = "true")
public class PushJobScheduler {
    private static final int BATCH_SIZE = 50;
    private static final int SUBSCRIPTION_BATCH_SIZE = 100;
    private static final int MAX_ATTEMPTS = 5;
    private static final Set<String> INVALID_TOPIC_TOKENS = Set.of(
            "invalid-registration-token", "registration-token-not-registered", "not-found", "unregistered");

    private final PushJobRepository jobs;
    private final PushDeviceRepository devices;
    private final TopicSubscriptionRepository subscriptions;
    private final FirebaseMessaging firebase;
    private final ObjectMapper json;

    @Scheduled(fixedDelayString = "${notification.push.poll-delay-ms:3000}")
    public void process() {
        runSafely("토픽 구독", this::syncSubscriptions);
        runSafely("푸시 발송", this::sendJobs);
    }

    @Scheduled(fixedDelay = 60000)
    public void cleanUnsubscribedTokens() {
        subscriptions.deleteDetachedTokens(SUBSCRIPTION_BATCH_SIZE);
    }

    private void syncSubscriptions(UUID lease) {
        var byTopic = subscriptions.claim(lease, SUBSCRIPTION_BATCH_SIZE).stream()
                .collect(Collectors.groupingBy(Change::topic));
        byTopic.forEach((topic, changes) -> {
            var byDesiredState = changes.stream().collect(Collectors.partitioningBy(Change::subscribe));
            syncTopicSafely(topic, byDesiredState.get(false), false, lease);
            syncTopicSafely(topic, byDesiredState.get(true), true, lease);
        });
    }

    private void syncTopicSafely(String topic, List<Change> changes, boolean subscribe, UUID lease) {
        try {
            syncTopic(topic, changes, subscribe, lease);
        } catch (RuntimeException e) {
            Operations.failure("FCM_SUBSCRIPTION", e);
        }
    }

    private void syncTopic(String topic, List<Change> changes, boolean subscribe, UUID lease) {
        if (changes.isEmpty()) {
            return;
        }
        var tokens = changes.stream().map(Change::token).toList();
        TopicManagementResponse result;
        try {
            result = subscribe
                    ? firebase.subscribeToTopic(tokens, topic)
                    : firebase.unsubscribeFromTopic(tokens, topic);
        } catch (FirebaseMessagingException e) {
            Operations.failure("FCM_SUBSCRIPTION", e);
            tokens.forEach(token -> subscriptions.finish(token, topic, lease, null));
            return;
        }
        var errors = result.getErrors().stream().collect(Collectors.toMap(
                TopicManagementResponse.Error::getIndex, TopicManagementResponse.Error::getReason));
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            String reason = errors.get(i);
            if (reason == null) {
                subscriptions.finish(token, topic, lease, subscribe);
            } else if (INVALID_TOPIC_TOKENS.contains(reason.toLowerCase(Locale.ROOT).replace('_', '-'))) {
                devices.invalidate(token);
                subscriptions.finish(token, topic, lease, false);
            } else {
                subscriptions.finish(token, topic, lease, null);
            }
        }
    }

    private void sendJobs(UUID lease) {
        var claimed = jobs.claim(lease, BATCH_SIZE);
        if (claimed.isEmpty()) return;
        var report = new PushReport();
        var deviceJobs = new ArrayList<ClaimedJob>();
        var topicJobs = new ArrayList<ClaimedJob>();
        for (var job : claimed) {
            if (job.expired()) {
                report.finish(job.id(), lease, PushJobStatus.SKIPPED, "EXPIRED", 0);
            } else if (job.attempts() > MAX_ATTEMPTS) {
                report.finish(job.id(), lease, PushJobStatus.FAILED, "ATTEMPTS_EXHAUSTED", 0);
            } else if (job.topic() == null) {
                deviceJobs.add(job);
            } else {
                topicJobs.add(job);
            }
        }
        try {
            sendDevices(deviceJobs, lease, report);
        } catch (RuntimeException e) {
            Operations.failure("FCM_DEVICE_SEND", e);
        }
        topicJobs.forEach(job -> {
            try {
                sendTopic(job, lease, report);
            } catch (RuntimeException e) {
                Operations.failure("FCM_TOPIC_SEND", e);
            }
        });
        report.record();
    }

    private final class PushReport {
        private final long start = System.nanoTime();
        private int sent, failed, retried, skipped;
        private String firstError;

        void finish(long id, UUID lease, PushJobStatus status, String code, int delay) {
            jobs.finish(id, lease, status, code, delay);
            switch (status) {
                case SENT -> sent++;
                case FAILED -> failed++;
                case PENDING -> retried++;
                case SKIPPED -> skipped++;
            }
            if (firstError == null && (status == PushJobStatus.FAILED || status == PushJobStatus.PENDING))
                firstError = code;
        }

        void record() {
            Operations.push(sent, retried, failed, skipped, firstError, (System.nanoTime() - start) / 1_000_000);
        }
    }

    private void sendTopic(ClaimedJob job, UUID lease, PushReport report) {
        // 만료/회수된 작업은 발송하지 않고, 해당 샤드의 구독 상태만 확인한다.
        if (!jobs.renewTopicLease(job.id(), lease)) {
            return;
        }
        if (subscriptions.hasOutstandingChanges(job.topic())) {
            if (job.attempts() != 1 || !jobs.fallbackTopic(job.id(), lease)) {
                jobs.deferTopic(job.id(), lease);
            }
            return;
        }
        try {
            var payload = parse(job);
            firebase.send(Message.builder().setTopic(job.topic()).setNotification(notification(payload))
                    .putAllData(payload.data()).build());
            report.finish(job.id(), lease, PushJobStatus.SENT, null, 0);
        } catch (JacksonException e) {
            report.finish(job.id(), lease, PushJobStatus.FAILED, "INVALID_PAYLOAD", 0);
        } catch (FirebaseMessagingException e) {
            recordFailure(report, job, null, lease, e);
        }
    }

    private void sendDevices(List<ClaimedJob> batch, UUID lease, PushReport report) {
        if (batch.isEmpty()) {
            return;
        }
        var eligibleDevices = jobs.eligibleDevices(batch.stream().map(ClaimedJob::id).toList(), lease);
        var eligible = new ArrayList<DeviceDelivery>();
        for (var job : batch) {
            var device = eligibleDevices.get(job.id());
            if (device == null) {
                report.finish(job.id(), lease, PushJobStatus.SKIPPED, "DEVICE_NOT_ELIGIBLE", 0);
                continue;
            }
            try {
                // 선점 이후 회원탈퇴 등으로 본문이 정리될 수 있으므로 발송 직전 조회한 값 사용.
                eligible.add(new DeviceDelivery(job, device.token(), json.readValue(device.payload(), Payload.class)));
            } catch (JacksonException e) {
                report.finish(job.id(), lease, PushJobStatus.FAILED, "INVALID_PAYLOAD", 0);
            }
        }
        if (eligible.isEmpty()) {
            return;
        }

        BatchResponse result;
        try {
            result = sendDeviceBatch(eligible);
        } catch (FirebaseMessagingException e) {
            eligible.forEach(delivery -> recordFailure(report, delivery.job(), delivery.token(), lease, e));
            return;
        }
        // FCM 응답은 요청 기기 순서대로 돌아온다.
        for (int i = 0; i < eligible.size(); i++) {
            var delivery = eligible.get(i);
            var response = result.getResponses().get(i);
            if (response.isSuccessful()) {
                report.finish(delivery.job().id(), lease, PushJobStatus.SENT, null, 0);
            } else {
                recordFailure(report, delivery.job(), delivery.token(), lease, response.getException());
            }
        }
    }

    private BatchResponse sendDeviceBatch(List<DeviceDelivery> deliveries) throws FirebaseMessagingException {
        var first = deliveries.getFirst().payload();
        if (deliveries.size() > 1 && deliveries.stream().allMatch(item -> first.equals(item.payload()))) {
            return firebase.sendEachForMulticast(MulticastMessage.builder().setNotification(notification(first))
                    .putAllData(first.data()).addAllTokens(deliveries.stream().map(DeviceDelivery::token).toList()).build());
        }
        return firebase.sendEach(deliveries.stream().map(item -> Message.builder().setToken(item.token())
                .setNotification(notification(item.payload())).putAllData(item.payload().data()).build()).toList());
    }

    private void recordFailure(PushReport report, ClaimedJob job, String token, UUID lease, FirebaseMessagingException error) {
        MessagingErrorCode code = error.getMessagingErrorCode();
        if (code == MessagingErrorCode.UNREGISTERED && token != null) {
            devices.invalidate(token);
        }
        if (job.attempts() >= MAX_ATTEMPTS || code == MessagingErrorCode.UNREGISTERED
                || code == MessagingErrorCode.INVALID_ARGUMENT || code == MessagingErrorCode.SENDER_ID_MISMATCH
                || code == MessagingErrorCode.THIRD_PARTY_AUTH_ERROR) {
            report.finish(job.id(), lease, PushJobStatus.FAILED, errorCode(error), 0);
            return;
        }
        int backoff = 10 * (1 << (job.attempts() - 1));
        if (code == MessagingErrorCode.QUOTA_EXCEEDED) {
            backoff = Math.max(backoff, 60);
        }
        report.finish(job.id(), lease, PushJobStatus.PENDING, errorCode(error), backoff);
    }

    private Payload parse(ClaimedJob job) {
        return json.readValue(job.payload(), Payload.class);
    }

    private static Notification notification(Payload payload) {
        // 배포 전에 이미 대기 중이던 메시지도 같은 기준으로 처리한다.
        var text = DisplayText.forPush(payload.data().get("type"), payload.title(), payload.body());
        return Notification.builder().setTitle(text.title()).setBody(text.body()).build();
    }

    private static String errorCode(FirebaseMessagingException error) {
        return error.getMessagingErrorCode() == null ? error.getErrorCode().name() : error.getMessagingErrorCode().name();
    }

    private void runSafely(String task, Consumer<UUID> operation) {
        try {
            operation.accept(UUID.randomUUID());
        } catch (RuntimeException e) {
            Operations.failure(task, e);
        }
    }

    private record DeviceDelivery(ClaimedJob job, String token, Payload payload) {}
}
