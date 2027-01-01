package com.irummate.domain.notification.scheduler;

import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.SendResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.TopicManagementResponse;
import com.irummate.domain.notification.entity.PushJobStatus;
import com.irummate.domain.notification.repository.PushDeviceRepository;
import com.irummate.domain.notification.repository.PushJobRepository;
import com.irummate.domain.notification.repository.PushJobRepository.ClaimedJob;
import com.irummate.domain.notification.repository.TopicSubscriptionRepository;
import com.irummate.domain.notification.repository.TopicSubscriptionRepository.Change;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PushJobSchedulerShardTest {
    private final PushJobRepository jobs = mock(PushJobRepository.class);
    private final TopicSubscriptionRepository subscriptions = mock(TopicSubscriptionRepository.class);
    private final FirebaseMessaging firebase = mock(FirebaseMessaging.class);
    private final PushJobScheduler scheduler = new PushJobScheduler(jobs, mock(PushDeviceRepository.class),
            subscriptions, firebase, JsonMapper.builder().build());

    @Test
    void blockedShardFallsBackWithoutBlockingOtherShards() throws Exception {
        when(jobs.claim(any(UUID.class), anyInt())).thenReturn(List.of(
                job(1, "service-announcements-1", 1), job(2, "service-announcements-2", 1),
                job(3, "dorm-notices-1", 1)));
        when(jobs.renewTopicLease(anyLong(), any(UUID.class))).thenReturn(true);
        when(subscriptions.hasOutstandingChanges("service-announcements-1")).thenReturn(true);
        when(jobs.fallbackTopic(eq(1L), any(UUID.class))).thenReturn(true);

        scheduler.process();

        verify(jobs).fallbackTopic(eq(1L), any(UUID.class));
        verify(jobs, never()).deferTopic(anyLong(), any(UUID.class));
        verify(firebase, times(2)).send(any(Message.class));
        verify(jobs).finish(eq(2L), any(UUID.class), eq(PushJobStatus.SENT), isNull(), eq(0));
        verify(jobs).finish(eq(3L), any(UUID.class), eq(PushJobStatus.SENT), isNull(), eq(0));
    }

    @Test
    void previouslyAttemptedOrTooEarlyJobDefersAndLostLeaseNeverSends() throws Exception {
        when(jobs.claim(any(UUID.class), anyInt())).thenReturn(List.of(
                job(1, "service-announcements-1", 2), job(2, "service-announcements-2", 1),
                job(3, "dorm-notices-1", 1)));
        when(jobs.renewTopicLease(eq(1L), any(UUID.class))).thenReturn(true);
        when(jobs.renewTopicLease(eq(2L), any(UUID.class))).thenReturn(true);
        when(subscriptions.hasOutstandingChanges(anyString())).thenReturn(true);

        scheduler.process();

        verify(jobs).deferTopic(eq(1L), any(UUID.class));
        verify(jobs).deferTopic(eq(2L), any(UUID.class));
        verify(jobs, never()).fallbackTopic(eq(1L), any(UUID.class));
        verify(jobs).fallbackTopic(eq(2L), any(UUID.class));
        verify(jobs, never()).fallbackTopic(eq(3L), any(UUID.class));
        verify(firebase, never()).send(any(Message.class));
    }

    @Test
    void sameTokenUsesSeparateTopicAndPreferenceChanges() throws Exception {
        when(subscriptions.claim(any(UUID.class), anyInt())).thenReturn(List.of(
                new Change("token", "service-announcements-1", true),
                new Change("token", "dorm-notices-1", false)));
        var result = mock(TopicManagementResponse.class);
        when(result.getErrors()).thenReturn(List.of());
        when(firebase.subscribeToTopic(List.of("token"), "service-announcements-1")).thenReturn(result);
        when(firebase.unsubscribeFromTopic(List.of("token"), "dorm-notices-1")).thenReturn(result);

        scheduler.process();

        verify(subscriptions).finish(eq("token"), eq("service-announcements-1"), any(UUID.class), eq(true));
        verify(subscriptions).finish(eq("token"), eq("dorm-notices-1"), any(UUID.class), eq(false));
    }

    @Test
    void usesFreshPayloadWhenDeviceJobWasRedactedAfterClaim() throws Exception {
        when(jobs.claim(any(UUID.class), anyInt())).thenReturn(List.of(job(1, null, 1)));
        when(jobs.eligibleDevices(eq(List.of(1L)), any(UUID.class))).thenReturn(Map.of(
                1L, new PushJobRepository.EligibleDevice("token", """
                        {"title":"title","body":"removed","data":{"type":"TEST"}}
                        """)));
        var response = mock(SendResponse.class);
        when(response.isSuccessful()).thenReturn(true);
        var batchResponse = mock(BatchResponse.class);
        when(batchResponse.getResponses()).thenReturn(List.of(response));
        when(firebase.sendEach(anyList())).thenAnswer(invocation -> {
            List<Message> messages = invocation.getArgument(0);
            assertThat(messages).hasSize(1);
            var notification = ReflectionTestUtils.getField(messages.getFirst(), "notification");
            assertThat(ReflectionTestUtils.getField(notification, "body")).isEqualTo("removed");
            return batchResponse;
        });

        scheduler.process();

        verify(firebase).sendEach(anyList());
        verify(jobs).finish(eq(1L), any(UUID.class), eq(PushJobStatus.SENT), isNull(), eq(0));
    }

    @Test
    void masksFreeTextForPushOnly() {
        for (String type : List.of("RECRUITMENT_ACTIVITY_UPDATED", "ADMIN_ANNOUNCEMENT", "DORM_NOTICE_NEW", "CHAT_MESSAGE")) {
            var text = com.irummate.domain.notification.entity.PushJob.DisplayText.forPush(type, "title", "private");
            assertThat(text.body()).doesNotContain("private");
            if (type.equals("ADMIN_ANNOUNCEMENT")) assertThat(text.title()).isNotEqualTo("title");
        }
    }

    private ClaimedJob job(long id, String topic, int attempts) {
        return new ClaimedJob(id, topic, """
                {"title":"title","body":"body","data":{"type":"TEST"}}
                """, attempts, false);
    }
}
