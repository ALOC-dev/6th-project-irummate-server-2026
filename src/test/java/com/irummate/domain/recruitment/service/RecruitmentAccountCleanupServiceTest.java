package com.irummate.domain.recruitment.service;

import com.irummate.domain.chat.service.RecruitmentChatRoomService;
import com.irummate.domain.recruitment.entity.RecruitmentCancelReason;
import com.irummate.domain.recruitment.entity.RecruitmentCloseReason;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;
import com.irummate.domain.recruitment.entity.RecruitmentHiddenReason;
import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.RecruitmentParticipants;
import com.irummate.domain.recruitment.entity.RecruitmentPriceType;
import com.irummate.domain.recruitment.entity.RecruitmentStatus;
import com.irummate.domain.recruitment.entity.RecruitmentVisibility;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.user.entity.Users;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RecruitmentAccountCleanupServiceTest {
    private final ZoneId zone = ZoneId.of("Asia/Seoul");
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 3, 14, 0);
    private final Users withdrawing = user(1L);
    private final Users otherAuthor = user(2L);
    private final RecruitmentsRepository recruitments = mock(RecruitmentsRepository.class);
    private final RecruitmentParticipantsRepository participants = mock(RecruitmentParticipantsRepository.class);
    private final RecruitmentChatRoomService chatRooms = mock(RecruitmentChatRoomService.class);
    private final RecruitmentNotificationService notifications = mock(RecruitmentNotificationService.class);
    private final RecruitmentAccountCleanupService service =
            new RecruitmentAccountCleanupService(recruitments, participants, chatRooms, notifications,
                    Clock.fixed(now.atZone(zone).toInstant(), zone));

    @Test
    void hidesAndCancelsOwnedActivityAndReleasesAJoinedSeatOnce() {
        Recruitments hosted = recruitment(11L, withdrawing);
        Recruitments joined = recruitment(12L, otherAuthor);
        joined.increaseParticipants(now.minusMinutes(20));
        assertThat(joined.getCloseReason()).isEqualTo(RecruitmentCloseReason.FULL);
        RecruitmentParticipants participation = RecruitmentParticipants.joinAsMember(joined, withdrawing, now.minusMinutes(20));

        when(recruitments.findForWithdrawal(1L, now, List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED)))
                .thenReturn(List.of(hosted, joined), List.of(hosted));
        when(participants.findAllByUser_IdAndStatusAndRecruitment_IdIn(1L, RecruitmentParticipantStatus.JOINED, List.of(12L)))
                .thenReturn(List.of(participation));

        service.withdraw(1L);
        service.withdraw(1L);

        assertThat(hosted.getStatus()).isEqualTo(RecruitmentStatus.CANCELLED);
        assertThat(hosted.getCancelReason()).isEqualTo(RecruitmentCancelReason.AUTHOR_WITHDRAWN.name());
        assertThat(hosted.getHiddenReason()).isEqualTo(RecruitmentHiddenReason.AUTHOR_WITHDRAWN);
        assertThat(hosted.isVisible()).isFalse();
        assertContentRemoved(hosted);
        assertThat(joined.getTitle()).isEqualTo("공동구매 모집");
        assertThat(joined.getPlace()).isEqualTo("생활관 로비");
        assertThat(joined.getAmount()).isEqualTo(10000);
        assertThat(participation.getStatus()).isEqualTo(RecruitmentParticipantStatus.LEFT);
        assertThat(participation.getLeftAt()).isEqualTo(now);
        assertThat(joined.getStatus()).isEqualTo(RecruitmentStatus.OPEN);
        assertThat(joined.getNowParticipants()).isEqualTo(1);
        verify(chatRooms).closeIfPresent(11L);
        verify(chatRooms).leaveIfPresent(12L, 1L, now);
        verify(chatRooms, times(2)).leaveStartedRooms(1L, now);
        verify(notifications, times(2)).redactAuthorContent(1L, List.of(hosted.getPublicId()));
        verify(notifications).cancelled(hosted);
        verify(notifications).reopenedAfterLeave(joined, 1L);
        verifyNoMoreInteractions(chatRooms, notifications);
    }

    @Test
    void hidesAnAlreadyCancelledActivityWithoutSendingAnotherCancellation() {
        Recruitments hosted = recruitment(11L, withdrawing);
        hosted.cancel("기존 취소 사유", now.minusMinutes(10));
        when(recruitments.findForWithdrawal(1L, now, List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED)))
                .thenReturn(List.of(hosted));

        service.withdraw(1L);

        assertThat(hosted.getHiddenReason()).isEqualTo(RecruitmentHiddenReason.AUTHOR_WITHDRAWN);
        assertThat(hosted.getCancelReason()).isEqualTo("탈퇴한 사용자가 취소한 활동입니다.");
        assertThat(hosted.getCanceledAt()).isEqualTo(now.minusMinutes(10));
        assertContentRemoved(hosted);
        verify(chatRooms).closeIfPresent(11L);
        verify(chatRooms).leaveStartedRooms(1L, now);
        verifyNoInteractions(participants);
        verify(notifications).redactAuthorContent(1L, List.of(hosted.getPublicId()));
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void removesContentAndOnlyLeavesChatForActivityThatStartsWhileWaitingForItsLock() {
        Recruitments hosted = recruitment(11L, withdrawing);
        Clock advancingClock = mock(Clock.class);
        when(advancingClock.getZone()).thenReturn(zone);
        when(advancingClock.instant()).thenReturn(now.atZone(zone).toInstant(),
                hosted.getActivityAt().atZone(zone).toInstant());
        when(recruitments.findForWithdrawal(1L, now, List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED)))
                .thenReturn(List.of(hosted));
        var timedService = new RecruitmentAccountCleanupService(recruitments, participants, chatRooms, notifications,
                advancingClock);

        timedService.withdraw(1L);

        assertThat(hosted.getStatus()).isEqualTo(RecruitmentStatus.OPEN);
        assertThat(hosted.getHiddenReason()).isEqualTo(RecruitmentHiddenReason.AUTHOR_WITHDRAWN);
        assertContentRemoved(hosted);
        verify(chatRooms).leaveStartedRooms(1L, hosted.getActivityAt());
        verifyNoMoreInteractions(chatRooms);
        verifyNoInteractions(participants);
        verify(notifications).redactAuthorContent(1L, List.of(hosted.getPublicId()));
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void removesContentFromEndedAndPreviouslyHiddenOwnedActivitiesWithoutChangingTheirHistory() {
        Recruitments ended = recruitment(11L, withdrawing, now.minusHours(1));
        ended.end(ended.getActivityAt());
        Recruitments banned = recruitment(12L, withdrawing);
        banned.cancelForAuthorBan(now.minusMinutes(10));
        int originalParticipants = ended.getNowParticipants();
        var endedAt = ended.getEndedAt();
        var cancelledAt = banned.getCanceledAt();
        when(recruitments.findForWithdrawal(1L, now, List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED)))
                .thenReturn(List.of(ended, banned));

        service.withdraw(1L);

        assertContentRemoved(ended);
        assertContentRemoved(banned);
        assertThat(ended.getStatus()).isEqualTo(RecruitmentStatus.ENDED);
        assertThat(ended.getEndedAt()).isEqualTo(endedAt);
        assertThat(ended.getNowParticipants()).isEqualTo(originalParticipants);
        assertThat(ended.getHiddenReason()).isEqualTo(RecruitmentHiddenReason.AUTHOR_WITHDRAWN);
        assertThat(banned.getStatus()).isEqualTo(RecruitmentStatus.CANCELLED);
        assertThat(banned.getCancelReason()).isEqualTo(RecruitmentCancelReason.AUTHOR_BANNED.name());
        assertThat(banned.getCanceledAt()).isEqualTo(cancelledAt);
        assertThat(banned.getHiddenReason()).isEqualTo(RecruitmentHiddenReason.AUTHOR_BANNED);
        verify(chatRooms).leaveStartedRooms(1L, now);
        verifyNoMoreInteractions(chatRooms);
        verifyNoInteractions(participants);
        verify(notifications).redactAuthorContent(1L, List.of(ended.getPublicId(), banned.getPublicId()));
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void banCancelsHostedActivityAndRemovesUpcomingParticipantOnlyOnce() {
        Recruitments hosted = recruitment(11L, withdrawing);
        Recruitments joined = recruitment(12L, otherAuthor);
        joined.increaseParticipants(now.minusMinutes(20));
        RecruitmentParticipants participation = RecruitmentParticipants.joinAsMember(joined, withdrawing, now.minusMinutes(20));
        when(recruitments.findBeforeActivityForAccountCleanup(1L, now, List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED)))
                .thenReturn(List.of(hosted, joined), List.of());
        when(participants.findAllByUser_IdAndStatusAndRecruitment_IdIn(1L, RecruitmentParticipantStatus.JOINED, List.of(12L)))
                .thenReturn(List.of(participation));

        service.ban(1L);
        service.ban(1L);

        assertThat(hosted.getStatus()).isEqualTo(RecruitmentStatus.CANCELLED);
        assertThat(hosted.getCancelReason()).isEqualTo(RecruitmentCancelReason.AUTHOR_BANNED.name());
        assertThat(hosted.getHiddenReason()).isEqualTo(RecruitmentHiddenReason.AUTHOR_BANNED);
        assertThat(hosted.isVisible()).isFalse();
        assertThat(hosted.getTitle()).isEqualTo("공동구매 모집");
        assertThat(hosted.getPlace()).isEqualTo("생활관 로비");
        assertThat(hosted.getAmount()).isEqualTo(10000);
        assertThat(participation.getStatus()).isEqualTo(RecruitmentParticipantStatus.REMOVED);
        assertThat(participation.getRemovalReason()).isEqualTo("관리자 조치로 참여가 취소되었습니다.");
        assertThat(joined.getNowParticipants()).isEqualTo(1);
        assertThat(joined.getStatus()).isEqualTo(RecruitmentStatus.OPEN);
        verify(chatRooms).closeIfPresent(11L);
        verify(chatRooms, times(2)).leaveAllRecruitmentRooms(1L, now);
        verify(notifications).cancelled(hosted);
        verify(notifications).reopenedAfterLeave(joined, 1L);
        verifyNoMoreInteractions(chatRooms, notifications);
    }

    @Test
    void banPreservesStartedActivitiesAndOnlyRevokesMembership() {
        Recruitments hosted = recruitment(11L, withdrawing);
        Clock advancingClock = mock(Clock.class);
        when(advancingClock.getZone()).thenReturn(zone);
        when(advancingClock.instant()).thenReturn(now.atZone(zone).toInstant(),
                hosted.getActivityAt().atZone(zone).toInstant());
        when(recruitments.findBeforeActivityForAccountCleanup(1L, now, List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED)))
                .thenReturn(List.of(hosted));

        new RecruitmentAccountCleanupService(recruitments, participants, chatRooms, notifications, advancingClock).ban(1L);

        assertThat(hosted.getStatus()).isEqualTo(RecruitmentStatus.OPEN);
        assertThat(hosted.isVisible()).isTrue();
        assertThat(hosted.getTitle()).isEqualTo("공동구매 모집");
        verify(chatRooms).leaveAllRecruitmentRooms(1L, hosted.getActivityAt());
        verifyNoMoreInteractions(chatRooms);
        verifyNoInteractions(participants, notifications);
    }

    private Users user(Long id) {
        Users user = mock(Users.class);
        when(user.getId()).thenReturn(id);
        return user;
    }

    private Recruitments recruitment(Long id, Users author) {
        return recruitment(id, author, now.plusHours(2));
    }

    private Recruitments recruitment(Long id, Users author, LocalDateTime activityAt) {
        return Recruitments.builder().id(id).author(author)
                .title("공동구매 모집").place("생활관 로비")
                .category(RecruitmentCategory.GROUP_BUY)
                .priceType(RecruitmentPriceType.FIXED).amount(10000)
                .status(RecruitmentStatus.OPEN).visibility(RecruitmentVisibility.VISIBLE)
                .activityAt(activityAt).deadlineAt(activityAt.minusHours(1))
                .nowParticipants(1).maxParticipants(2)
                .build();
    }

    private void assertContentRemoved(Recruitments recruitment) {
        assertThat(recruitment.getTitle()).isEqualTo("삭제된 모집글입니다.");
        assertThat(recruitment.getPlace()).isNull();
        assertThat(recruitment.getPriceType()).isNull();
        assertThat(recruitment.getAmount()).isNull();
        assertThat(recruitment.isVisible()).isFalse();
    }
}
