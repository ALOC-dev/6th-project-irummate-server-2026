package com.irummate.domain.recruitment.service;

import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.user.entity.Users;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.List;

import static com.irummate.domain.recruitment.RecruitmentTestIds.postUuid;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecruitmentNotificationServiceTest {
    private final RecruitmentParticipantsRepository participants = mock(RecruitmentParticipantsRepository.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final RecruitmentNotificationService service = new RecruitmentNotificationService(participants, notifications);
    private final OffsetDateTime start = OffsetDateTime.parse("2026-12-01T19:00:00+09:00");

    @Test
    void withdrawalUsesPublicIdsAndTheSameReplacementAsRecruitmentContent() {
        service.redactAuthorContent(1L, List.of(postUuid(11), postUuid(12)));

        verify(notifications).redactRecruitmentContent(1L, List.of(postUuid(11).toString(), postUuid(12).toString()),
                Recruitments.WITHDRAWN_TITLE);
        verifyNoInteractions(participants);
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void lastParticipantSendsOneFullNotificationToTheAuthor() {
        service.participantJoined(recruitment(), 2L, true);

        var event = publishedTo(List.of(1L));
        assertEquals("모집 정원이 찼어요", event.title());
        assertEquals("RECRUITMENT_PARTICIPANT_JOINED", event.type());
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void cancellationNotifiesAllJoinedMembersExceptTheAuthor() {
        when(participants.findJoinedUserIds(11L, RecruitmentParticipantStatus.JOINED))
                .thenReturn(List.of(1L, 2L, 3L));

        service.cancelled(recruitment());

        assertEquals("RECRUITMENT_CANCELLED", publishedTo(List.of(2L, 3L)).type());
    }

    @Test
    void reminderIncludesTheAuthorAndExpiresAtActivityStart() {
        when(participants.findJoinedUserIds(11L, RecruitmentParticipantStatus.JOINED))
                .thenReturn(List.of(1L, 2L, 3L));

        service.remindActivity(recruitment(), start);

        var event = publishedTo(List.of(1L, 2L, 3L));
        assertEquals("RECRUITMENT_ACTIVITY_REMINDER", event.type());
        assertEquals("11:" + start.toLocalDateTime(), event.sourceId());
        assertEquals(start, event.pushExpiresAt());
    }

    @Test
    void distinctUpdatesOfOnePostUseDifferentEventKeys() {
        when(participants.findJoinedUserIds(11L, RecruitmentParticipantStatus.JOINED))
                .thenReturn(List.of(1L, 2L));
        var recruitment = recruitment();

        service.activityDetailsChanged(recruitment);
        service.activityDetailsChanged(recruitment);

        var events = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(notifications, times(2)).publish(events.capture(), eq(List.of(2L)));
        assertNotEquals(events.getAllValues().get(0).key(), events.getAllValues().get(1).key());
    }

    // 각 알림이 모집글 상세로 연결되는지 공통 확인
    private NotificationEvent publishedTo(List<Long> recipients) {
        var captor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(notifications).publish(captor.capture(), eq(recipients));
        var event = captor.getValue();
        assertEquals(NotificationCategory.RECRUITMENT, event.category());
        assertEquals("RECRUITMENT", event.targetType());
        assertEquals(postUuid(11).toString(), event.targetId());
        return event;
    }

    // 작성자와 활동 시간만 포함한 알림 테스트용 모집글
    private Recruitments recruitment() {
        Users author = Users.builder().nickname("작성자").build();
        ReflectionTestUtils.setField(author, "id", 1L);
        return Recruitments.builder().id(11L).publicId(postUuid(11)).author(author).title("저녁 식사")
                .activityAt(start.toLocalDateTime()).build();
    }
}
