package com.irummate.domain.recruitment.service;

import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.chat.service.RecruitmentChatRoomService;
import com.irummate.domain.recruitment.dto.RecruitmentCancelRequestDto;
import com.irummate.domain.recruitment.dto.RecruitmentParticipantRemoveRequestDto;
import com.irummate.domain.recruitment.entity.*;
import com.irummate.domain.recruitment.repository.RecruitmentBookmarksRepository;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.moderation.ContentModerationService;
import com.irummate.global.util.HashIdsUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static com.irummate.domain.recruitment.RecruitmentTestIds.postUuid;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecruitmentReasonModerationTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-28T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final LocalDateTime now = LocalDateTime.now(clock);
    private final RecruitmentsRepository recruitments = mock(RecruitmentsRepository.class);
    private final RecruitmentParticipantsRepository participants = mock(RecruitmentParticipantsRepository.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final RecruitmentBookmarksRepository bookmarks = mock(RecruitmentBookmarksRepository.class);
    private final RecruitmentChatRoomService chatRooms = mock(RecruitmentChatRoomService.class);
    private final RecruitmentNotificationService notifications = mock(RecruitmentNotificationService.class);
    private final HashIdsUtils hashIds = new HashIdsUtils("recruitment-reason-test", "8");
    private final ContentModerationService moderation = new ContentModerationService();
    private final RecruitmentService recruitmentService = new RecruitmentService(
            moderation, recruitments, participants, users, bookmarks, clock, chatRooms, notifications, hashIds);
    private final RecruitmentParticipationService participationService = new RecruitmentParticipationService(
            recruitments, participants, users, hashIds, bookmarks, clock, chatRooms, notifications,
            mock(UserBlockService.class), moderation);

    private Recruitments recruitment;
    private RecruitmentParticipants member;

    @BeforeEach
    void setUp() {
        EntityManager entityManager = mock(EntityManager.class);
        when(entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'")).thenReturn(mock(Query.class));
        ReflectionTestUtils.setField(recruitmentService, "entityManager", entityManager);
        ReflectionTestUtils.setField(participationService, "entityManager", entityManager);

        recruitment = Recruitments.builder().id(11L).publicId(postUuid(11)).author(user(1L))
                .title("모집글").category(RecruitmentCategory.MEAL)
                .status(RecruitmentStatus.OPEN).visibility(RecruitmentVisibility.VISIBLE)
                .nowParticipants(2).maxParticipants(3)
                .deadlineAt(now.plusHours(1)).activityAt(now.plusHours(2)).build();
        member = RecruitmentParticipants.joinAsMember(recruitment, user(2L), now);
        when(recruitments.findByPublicIdForUpdate(postUuid(11))).thenReturn(Optional.of(recruitment));
        when(participants.findByRecruitment_IdAndUser_Id(11L, 2L)).thenReturn(Optional.of(member));
    }

    @ParameterizedTest
    @ValueSource(strings = {"f.u.c.k", "F U C K"})
    void blockedCancellationReasonDoesNotCancelRecruitment(String reason) {
        var error = assertThrows(BusinessException.class, () -> recruitmentService.cancelRecruitment(
                1L, postUuid(11), RecruitmentCancelRequestDto.builder().cancelReason(reason).build()));

        assertEquals(ErrorCode.INAPPROPRIATE_CONTENT, error.getErrorCode());
        assertEquals(RecruitmentStatus.OPEN, recruitment.getStatus());
        assertNull(recruitment.getCancelReason());
        assertNull(recruitment.getCanceledAt());
        verify(recruitments, never()).flush();
        verifyNoInteractions(chatRooms, notifications);
    }

    @ParameterizedTest
    @ValueSource(strings = {"f.u.c.k", "F U C K"})
    void blockedRemovalReasonDoesNotRemoveParticipant(String reason) {
        var error = assertThrows(BusinessException.class, () -> participationService.removeParticipant(
                1L, postUuid(11), removalRequest(reason)));

        assertEquals(ErrorCode.INAPPROPRIATE_CONTENT, error.getErrorCode());
        assertEquals(RecruitmentParticipantStatus.JOINED, member.getStatus());
        assertNull(member.getRemovalReason());
        assertNull(member.getLeftAt());
        assertEquals(2, recruitment.getNowParticipants());
        verifyNoInteractions(chatRooms, notifications);
    }

    @Test
    void cleanCancellationReasonPreservesExistingFlow() {
        var response = recruitmentService.cancelRecruitment(1L, postUuid(11),
                RecruitmentCancelRequestDto.builder().cancelReason("  일정 변경  ").build());

        assertEquals(RecruitmentStatus.CANCELLED, response.getStatus());
        assertEquals("일정 변경", response.getCancelReason());
        verify(chatRooms).close(11L);
        verify(recruitments).flush();
        verify(notifications).cancelled(recruitment);
    }

    @Test
    void cleanRemovalReasonPreservesExistingFlow() {
        var response = participationService.removeParticipant(1L, postUuid(11), removalRequest("  일정 불일치  "));

        assertEquals(RecruitmentParticipantStatus.REMOVED, response.getParticipantStatus());
        assertEquals("일정 불일치", response.getRemovalReason());
        assertEquals(1, recruitment.getNowParticipants());
        verify(chatRooms).leave(11L, 2L, now);
        verify(notifications).participantRemoved(recruitment, 2L);
    }

    private RecruitmentParticipantRemoveRequestDto removalRequest(String reason) {
        return RecruitmentParticipantRemoveRequestDto.builder()
                .targetUserId(hashIds.encode(2L)).removalReason(reason).build();
    }

    private Users user(Long id) {
        Users user = Users.builder().nickname("사용자" + id).build();
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
