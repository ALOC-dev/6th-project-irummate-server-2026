package com.irummate.domain.notification.service;

import com.irummate.domain.notification.dto.AdminNotificationRequest;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.repository.NotificationRepository;
import com.irummate.domain.notification.repository.PushJobRepository;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.mockito.Mockito.*;

class NotificationServicePushConfigTest {
    private final NotificationRepository inbox = mock(NotificationRepository.class);
    private final PushJobRepository pushJobs = mock(PushJobRepository.class);
    private final HashIdsUtils hashIds = new HashIdsUtils("push-config-test", "8");
    private final Set<Long> recipients = Set.of(7L);

    @ParameterizedTest
    @EnumSource(value = NotificationCategory.class, names = "CHAT", mode = EnumSource.Mode.EXCLUDE)
    void disabledPushStillStoresInboxForEveryNonChatCategory(NotificationCategory category) {
        NotificationService service = new NotificationService(inbox, pushJobs, hashIds, false);
        NotificationEvent event = event(category);
        when(inbox.insertInbox(event, recipients)).thenReturn(List.of(10L));

        service.publish(event, recipients);

        verify(inbox).insertInbox(event, recipients);
        verifyNoInteractions(pushJobs);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void normalNotificationEnqueuesOnlyWhenEnabled(boolean enabled) {
        NotificationService service = new NotificationService(inbox, pushJobs, hashIds, enabled);
        NotificationEvent event = event(NotificationCategory.RECRUITMENT);
        when(inbox.insertInbox(event, recipients)).thenReturn(List.of(10L));

        service.publish(event, recipients);

        verify(inbox).insertInbox(event, recipients);
        verify(pushJobs, times(enabled ? 1 : 0)).enqueueDevices(event, recipients, List.of(10L));
    }

    @Test
    void withdrawalRedactsPersistedPushEvenWhenPushIsDisabled() {
        var service = new NotificationService(inbox, pushJobs, hashIds, false);
        var targets = List.of(UUID.randomUUID().toString());

        service.redactRecruitmentContent(8L, targets, "removed");

        var order = inOrder(inbox, pushJobs);
        order.verify(inbox).lockWithdrawalNotifications(8L, targets);
        order.verify(inbox).redactRecruitmentBodies(targets, "removed");
        order.verify(pushJobs).redactRecruitmentBodies(targets, "removed");
        verifyNoMoreInteractions(inbox, pushJobs);
    }

    @Test
    void emptyWithdrawalTargetsDoNotTouchRepositories() {
        new NotificationService(inbox, pushJobs, hashIds, true)
                .redactRecruitmentContent(8L, List.of(), "removed");
        verifyNoInteractions(inbox, pushJobs);
    }

    @Test
    void emptyInboxInsertDoesNotCreateDuplicateJobsWhenEnabled() {
        NotificationService service = new NotificationService(inbox, pushJobs, hashIds, true);
        NotificationEvent event = event(NotificationCategory.RECRUITMENT);
        when(inbox.insertInbox(event, recipients)).thenReturn(List.of());

        service.publish(event, recipients);

        verifyNoInteractions(pushJobs);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void chatPushDoesNotStoreInboxAndHonorsServerFlag(boolean enabled) {
        NotificationService service = new NotificationService(inbox, pushJobs, hashIds, enabled);
        NotificationEvent event = NotificationEvent.chatMessage(10L, 20L);

        service.publish(event, recipients);

        verifyNoInteractions(inbox);
        verify(pushJobs, times(enabled ? 1 : 0)).enqueueDevices(event, recipients, List.of());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void allAnnouncementStoresInboxAndConditionallyCreatesTopicJob(boolean enabled) {
        NotificationService service = new NotificationService(inbox, pushJobs, hashIds, enabled);
        AdminNotificationRequest request = new AdminNotificationRequest(UUID.randomUUID(),
                AdminNotificationRequest.Audience.ALL, null, "title", "body");
        NotificationEvent event = announcement(request);
        when(inbox.registerAnnouncement(event.key())).thenReturn(true);

        service.publishAnnouncement(1L, request);

        verify(inbox).registerAnnouncement(event.key());
        verify(inbox).insertInbox(event, null);
        verify(pushJobs, times(enabled ? 1 : 0)).enqueueTopics(event);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void selectedAnnouncementStoresInboxAndConditionallyCreatesDeviceJob(boolean enabled) {
        NotificationService service = new NotificationService(inbox, pushJobs, hashIds, enabled);
        AdminNotificationRequest request = new AdminNotificationRequest(UUID.randomUUID(),
                AdminNotificationRequest.Audience.SELECTED, List.of(hashIds.encode(7L)), "title", "body");
        NotificationEvent event = announcement(request);
        when(inbox.registerAnnouncement(event.key())).thenReturn(true);
        when(inbox.insertInbox(event, recipients)).thenReturn(List.of(10L));

        service.publishAnnouncement(1L, request);

        verify(inbox).insertInbox(event, recipients);
        verify(pushJobs, times(enabled ? 1 : 0)).enqueueDevices(event, recipients, List.of(10L));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dormNoticeUsesBroadcastAndHonorsGlobalPushFlag(boolean enabled) {
        var service = new NotificationService(inbox, pushJobs, hashIds, enabled);
        var event = new NotificationEvent(NotificationCategory.DORM_NOTICE, "DORM_NOTICE_NEW",
                "42", "새 기숙사 공지", "title", "NOTIFICATIONS", null);
        service.publishDormNotice("42", "title");
        verify(inbox).insertInbox(event, null);
        verify(pushJobs, times(enabled ? 1 : 0)).enqueueTopics(event);
    }

    @Test
    void missingPropertyDefaultsToDisabled() {
        contextRunner().run(context -> {
            NotificationEvent event = event(NotificationCategory.MATCHING);
            when(inbox.insertInbox(event, recipients)).thenReturn(List.of(10L));

            context.getBean(NotificationService.class).publish(event, recipients);

            verify(inbox).insertInbox(event, recipients);
            verifyNoInteractions(pushJobs);
        });
    }

    @Test
    void enabledPropertyTurnsOnPushJobCreation() {
        contextRunner().withPropertyValues("notification.push.enabled=true").run(context -> {
            NotificationEvent event = event(NotificationCategory.MATCHING);
            when(inbox.insertInbox(event, recipients)).thenReturn(List.of(10L));

            context.getBean(NotificationService.class).publish(event, recipients);

            verify(pushJobs).enqueueDevices(event, recipients, List.of(10L));
        });
    }

    private ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withBean(NotificationRepository.class, () -> inbox)
                .withBean(PushJobRepository.class, () -> pushJobs)
                .withBean(HashIdsUtils.class, () -> hashIds)
                .withUserConfiguration(NotificationService.class);
    }

    private NotificationEvent event(NotificationCategory category) {
        return new NotificationEvent(category, "TEST_EVENT", "1", "title", "body", "NOTIFICATIONS", null);
    }

    private NotificationEvent announcement(AdminNotificationRequest request) {
        return new NotificationEvent(NotificationCategory.ADMIN_NOTICE, "ADMIN_ANNOUNCEMENT",
                "1:" + request.requestId(), request.title(), request.body(), "NOTIFICATIONS", null);
    }
}
