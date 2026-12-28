package com.irummate.domain.recruitment.service;

import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.chat.service.RecruitmentChatRoomService;

import com.irummate.domain.recruitment.dto.RecruitmentSort;
import com.irummate.domain.recruitment.dto.RecruitmentDetailResponseDto;
import com.irummate.domain.recruitment.dto.RecruitmentLeaveResponseDto;
import com.irummate.domain.recruitment.dto.RecruitmentParticipationView;
import com.irummate.domain.recruitment.dto.RecruitmentResponseDto;
import com.irummate.domain.recruitment.entity.*;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentBookmarksRepository;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.moderation.ContentModerationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.irummate.domain.recruitment.RecruitmentTestIds.postUuid;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecruitmentParticipationResponseTest {
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    private final RecruitmentsRepository recruitments = mock(RecruitmentsRepository.class);
    private final UserBlockService userBlockService = mock(UserBlockService.class);
    private final RecruitmentParticipantsRepository participants = mock(RecruitmentParticipantsRepository.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final RecruitmentBookmarksRepository bookmarks = mock(RecruitmentBookmarksRepository.class);
    private final HashIdsUtils hashIdsUtils = new HashIdsUtils("test-salt", "8");
    private final RecruitmentService service = new RecruitmentService(recruitments, participants, users, bookmarks, Clock.system(ZoneId.of("Asia/Seoul")), mock(RecruitmentChatRoomService.class), mock(RecruitmentNotificationService.class), hashIdsUtils);
    private final RecruitmentParticipationService participationService =
            new RecruitmentParticipationService(recruitments, participants, users, hashIdsUtils, bookmarks, Clock.system(ZoneId.of("Asia/Seoul")), mock(RecruitmentChatRoomService.class), mock(RecruitmentNotificationService.class), userBlockService, new ContentModerationService());
    private final Users viewer = user(2L);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void authorFlagDistinguishesTwoNullNicknames(boolean withdrawn) {
        Users author = Users.builder().oauthId("author").build();
        ReflectionTestUtils.setField(author, "id", 1L);
        if (withdrawn) author.withdraw();
        Recruitments post = recruitment(author);
        var list = RecruitmentResponseDto.from(post, RecruitmentParticipationView.NONE, false, now, "id");
        var detail = RecruitmentDetailResponseDto.from(post, RecruitmentParticipationView.NONE, null, false, now, "id");
        assertNull(list.getAuthorNickname());
        assertNull(detail.getAuthorNickname());
        assertEquals(withdrawn, list.isAuthorWithdrawn());
        assertEquals(withdrawn, detail.isAuthorWithdrawn());
    }

    @Test
    void bannedAuthorIsMaskedInListAndDetailAndRestoredOnUnban() {
        Users author = user(1L);
        ReflectionTestUtils.setField(author, "profileImageUrl", "https://example.com/profile.png");
        Recruitments post = recruitment(author);
        var row = mock(RecruitmentsRepository.RecruitmentListRow.class);
        when(row.getRecruitment()).thenReturn(post);
        when(row.getAuthorId()).thenReturn(1L);
        when(row.getAuthorNickname()).thenReturn(author.getNickname());
        when(row.getAuthorProfileImageUrl()).thenReturn(author.getProfileImageUrl());
        when(row.isAuthorBanned()).thenAnswer(invocation -> author.getStatus() == com.irummate.domain.user.entity.UserStatus.BANNED);
        when(recruitments.findRecruitmentList(2L, null, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 11)))
                .thenReturn(List.of(row));
        stubDetail(post, null, false, false);
        author.ban();

        var list = service.getRecruitments(2L, null, RecruitmentSort.LATEST, null, null, null, 10).getItems().getFirst();
        var detail = service.getRecruitment(2L, postUuid(11));
        assertEquals("제재된 사용자", list.getAuthorNickname());
        assertEquals(list.getAuthorNickname(), detail.getAuthorNickname());
        assertNull(list.getAuthorId());
        assertNull(detail.getAuthorId());
        assertNull(list.getAuthorProfileImageUrl());
        assertNull(detail.getAuthorProfileImageUrl());
        assertFalse(list.isJoinable());
        assertFalse(detail.isJoinable());

        author.unban();
        list = service.getRecruitments(2L, null, RecruitmentSort.LATEST, null, null, null, 10).getItems().getFirst();
        detail = service.getRecruitment(2L, postUuid(11));
        assertEquals(author.getNickname(), list.getAuthorNickname());
        assertEquals(author.getNickname(), detail.getAuthorNickname());
        assertEquals(author.getProfileImageUrl(), list.getAuthorProfileImageUrl());
        assertEquals(author.getProfileImageUrl(), detail.getAuthorProfileImageUrl());
    }

    @Test
    void bannedAuthorsCancelledHistoryStaysCancelledAfterUnban() {
        Users author = user(1L);
        ReflectionTestUtils.setField(author, "profileImageUrl", "https://example.com/profile.png");
        Recruitments post = recruitment(author);
        author.ban();
        post.cancelForAuthorBan(now);
        when(participants.findAllByUser_IdOrderByJoinedAtDescIdDesc(2L, PageRequest.of(0, 10)))
                .thenReturn(List.of(participant(post, RecruitmentParticipationView.JOINED)));
        var history = participationService.getMyParticipation(2L, 0, 10).getFirst();
        assertEquals("제재된 사용자", history.getAuthorNickname());
        assertNull(history.getAuthorProfileImageUrl());
        assertNull(history.getAuthorId());
        assertEquals(RecruitmentStatus.CANCELLED, history.getStatus());
        assertEquals(RecruitmentHiddenReason.AUTHOR_BANNED, history.getHiddenReason());
        assertEquals(RecruitmentVisibility.HIDDEN, history.getVisibility());
        assertFalse(history.isJoinable());

        author.unban();
        history = participationService.getMyParticipation(2L, 0, 10).getFirst();
        assertEquals(author.getNickname(), history.getAuthorNickname());
        assertEquals(author.getProfileImageUrl(), history.getAuthorProfileImageUrl());
        assertEquals(RecruitmentStatus.CANCELLED, history.getStatus());
        assertEquals(RecruitmentVisibility.HIDDEN, history.getVisibility());
        assertFalse(history.isJoinable());
    }

    @ParameterizedTest
    @EnumSource(RecruitmentParticipationView.class)
    void listAndDetailReturnSameViewerStateAndJoinability(RecruitmentParticipationView expected) {
        Recruitments recruitment = recruitment(expected == RecruitmentParticipationView.MINE ? viewer : user(1L));
        RecruitmentParticipants participant = participant(recruitment, expected);
        RecruitmentsRepository.RecruitmentListRow row = mock(RecruitmentsRepository.RecruitmentListRow.class);
        when(row.getRecruitment()).thenReturn(recruitment);
        when(row.getAuthorId()).thenReturn(recruitment.getAuthor().getId());
        when(row.getAuthorNickname()).thenReturn(recruitment.getAuthor().getNickname());
        when(row.getParticipantStatus()).thenReturn(participant == null ? null : participant.getStatus());
        when(recruitments.findRecruitmentList(2L, null, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 11)))
                .thenReturn(List.of(row));
        stubDetail(recruitment, participant, false, false);

        RecruitmentResponseDto list = service.getRecruitments(2L, null, RecruitmentSort.LATEST, null, null, null, 10).getItems().getFirst();
        RecruitmentDetailResponseDto detail = service.getRecruitment(2L, postUuid(11));

        assertEquals(hashIdsUtils.encode(recruitment.getAuthor().getId()), list.getAuthorId());
        assertEquals(list.getAuthorId(), detail.getAuthorId());
        assertEquals(expected, list.getParticipating());
        assertEquals(expected, detail.getParticipating());
        assertEquals(expected == RecruitmentParticipationView.NONE, list.isJoinable());
        assertEquals(list.isJoinable(), detail.isJoinable());
        assertEquals(expected == RecruitmentParticipationView.NONE ? 5000 : 6667, list.getEstimatedFee());
        assertEquals(list.getEstimatedFee(), detail.getEstimatedFee());
        assertEquals(expected == RecruitmentParticipationView.REMOVED ? "제외 사유" : null,
                detail.getRemovalReason());
    }

    @ParameterizedTest
    @EnumSource(value = RecruitmentParticipationView.class, names = {"MINE", "JOINED", "LEFT", "REMOVED"})
    void historyPreservesAllParticipationStates(RecruitmentParticipationView expected) {
        Recruitments recruitment = recruitment(expected == RecruitmentParticipationView.MINE ? viewer : user(1L));
        when(participants.findAllByUser_IdOrderByJoinedAtDescIdDesc(2L, PageRequest.of(0, 10)))
                .thenReturn(List.of(participant(recruitment, expected)));

        RecruitmentResponseDto response = participationService.getMyParticipation(2L, 0, 10).getFirst();

        assertEquals(hashIdsUtils.encode(recruitment.getAuthor().getId()), response.getAuthorId());
        assertEquals(expected, response.getParticipating());
        assertFalse(response.isJoinable());
    }

    @Test
    void hiddenHistoryPreservesOwnRemovalStateWithoutExposingPostInformation() {
        Recruitments recruitment = recruitment(user(1L));
        ReflectionTestUtils.setField(recruitment, "visibility", RecruitmentVisibility.HIDDEN);
        when(participants.findAllByUser_IdOrderByJoinedAtDescIdDesc(2L, PageRequest.of(0, 10)))
                .thenReturn(List.of(participant(recruitment, RecruitmentParticipationView.REMOVED)));

        RecruitmentResponseDto response = participationService.getMyParticipation(2L, 0, 10).getFirst();

        assertEquals(RecruitmentParticipationView.REMOVED, response.getParticipating());
        assertFalse(response.isJoinable());
        assertEquals("숨겨진 게시글입니다.", response.getTitle());
        assertNull(response.getAuthorId());
        assertNull(response.getPlace());
        assertNull(response.getAmount());
        verify(userBlockService).findBlockedIdsAmong(2L, List.of());
    }

    @Test
    void blockedAuthorHistoryKeepsTitlesAndChecksEachAuthorOncePerPage() {
        Recruitments first = recruitment(user(1L));
        Recruitments second = recruitment(user(1L));
        ReflectionTestUtils.setField(second, "id", 12L);
        ReflectionTestUtils.setField(second, "title", "다른 모집글");
        when(participants.findAllByUser_IdOrderByJoinedAtDescIdDesc(2L, PageRequest.of(0, 10)))
                .thenReturn(List.of(participant(first, RecruitmentParticipationView.JOINED),
                        participant(second, RecruitmentParticipationView.JOINED)));
        when(userBlockService.findBlockedIdsAmong(2L, List.of(1L))).thenReturn(Set.of(1L));

        var history = participationService.getMyParticipation(2L, 0, 10);

        assertEquals(List.of("모집글", "다른 모집글"), history.stream().map(RecruitmentResponseDto::getTitle).toList());
        for (var item : history) {
            assertEquals("차단한 사용자", item.getAuthorNickname());
            assertNull(item.getAuthorId());
            assertNull(item.getAuthorProfileImageUrl());
            assertEquals(RecruitmentVisibility.VISIBLE, item.getVisibility());
            assertEquals(RecruitmentParticipationView.JOINED, item.getParticipating());
            assertFalse(item.isJoinable());
        }
        verify(userBlockService).findBlockedIdsAmong(2L, List.of(1L));
        verifyNoMoreInteractions(userBlockService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void listAndDetailReturnCurrentUsersBookmarkFlag(boolean bookmarked) {
        Recruitments recruitment = recruitment(user(1L));
        var row = mock(RecruitmentsRepository.RecruitmentListRow.class);
        when(row.getRecruitment()).thenReturn(recruitment);
        when(row.getAuthorId()).thenReturn(1L);
        when(row.isBookmarked()).thenReturn(bookmarked);
        when(recruitments.findRecruitmentList(2L, null, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 11)))
                .thenReturn(List.of(row));
        stubDetail(recruitment, null, bookmarked, false);

        var list = service.getRecruitments(2L, null, RecruitmentSort.LATEST, null, null, null, 10).getItems().getFirst();
        verifyNoInteractions(bookmarks);
        var detail = service.getRecruitment(2L, postUuid(11));

        assertEquals(bookmarked, list.isBookmarked());
        assertEquals(bookmarked, detail.isBookmarked());
        JsonMapper mapper = JsonMapper.builder().build();
        assertEquals(bookmarked, mapper.readValue(mapper.writeValueAsString(list), Map.class).get("bookmarked"));
        assertEquals(bookmarked, mapper.readValue(mapper.writeValueAsString(detail), Map.class).get("bookmarked"));
        verifyNoInteractions(users, participants, bookmarks, userBlockService);
    }

    @Test
    void viewerBlockedByAuthorCanSeePostButCannotJoinAndPaysCurrentMemberEstimate() {
        Recruitments recruitment = recruitment(user(1L));
        var row = mock(RecruitmentsRepository.RecruitmentListRow.class);
        when(row.getRecruitment()).thenReturn(recruitment);
        when(row.getAuthorId()).thenReturn(1L);
        when(row.isBlockedByAuthor()).thenReturn(true);
        when(recruitments.findRecruitmentList(2L, null, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 11)))
                .thenReturn(List.of(row));
        stubDetail(recruitment, null, false, true);

        var list = service.getRecruitments(2L, null, RecruitmentSort.LATEST, null, null, null, 10).getItems().getFirst();
        var detail = service.getRecruitment(2L, postUuid(11));

        assertEquals("모집글", list.getTitle());
        assertEquals(list.getTitle(), detail.getTitle());
        assertEquals(RecruitmentParticipationView.NONE, detail.getParticipating());
        assertFalse(list.isJoinable());
        assertFalse(detail.isJoinable());
        assertEquals(6667, list.getEstimatedFee());
        assertEquals(list.getEstimatedFee(), detail.getEstimatedFee());
        verifyNoInteractions(users, participants, bookmarks, userBlockService);
    }

    @Test
    void historyLoadsBookmarkFlagsOnceForWholePageIncludingMaskedRows() {
        Recruitments visible = recruitment(user(1L));
        Recruitments hidden = recruitment(user(3L));
        ReflectionTestUtils.setField(hidden, "id", 12L);
        ReflectionTestUtils.setField(hidden, "visibility", RecruitmentVisibility.HIDDEN);
        when(participants.findAllByUser_IdOrderByJoinedAtDescIdDesc(2L, PageRequest.of(0, 10)))
                .thenReturn(List.of(participant(visible, RecruitmentParticipationView.JOINED),
                        participant(hidden, RecruitmentParticipationView.REMOVED)));
        when(bookmarks.findBookmarkedRecruitmentIds(2L, List.of(11L, 12L))).thenReturn(List.of(12L));

        var response = participationService.getMyParticipation(2L, 0, 10);

        assertFalse(response.getFirst().isBookmarked());
        assertTrue(response.getLast().isBookmarked());
        assertEquals("숨겨진 게시글입니다.", response.getLast().getTitle());
        assertNull(response.getLast().getAuthorId());
        verify(bookmarks).findBookmarkedRecruitmentIds(2L, List.of(11L, 12L));
        verifyNoMoreInteractions(bookmarks);
        verify(userBlockService).findBlockedIdsAmong(2L, List.of(1L));
    }

    @ParameterizedTest
    @CsvSource({
            "OPEN,VISIBLE,3,5,1,2,true",
            "CLOSED,VISIBLE,3,5,1,2,false",
            "CANCELLED,VISIBLE,3,5,1,2,false",
            "ENDED,VISIBLE,3,5,1,2,false",
            "OPEN,HIDDEN,3,5,1,2,false",
            "OPEN,VISIBLE,5,5,1,2,false",
            "OPEN,VISIBLE,3,5,-1,2,false",
            "OPEN,VISIBLE,3,5,1,-1,false"
    })
    void joinabilityAlsoDependsOnPostStateAndTime(RecruitmentStatus status, RecruitmentVisibility visibility,
                                                int count, int capacity, int deadlineDays, int activityDays,
                                                boolean expected) {
        Recruitments recruitment = recruitment(user(1L));
        ReflectionTestUtils.setField(recruitment, "status", status);
        ReflectionTestUtils.setField(recruitment, "visibility", visibility);
        ReflectionTestUtils.setField(recruitment, "nowParticipants", count);
        ReflectionTestUtils.setField(recruitment, "maxParticipants", capacity);
        ReflectionTestUtils.setField(recruitment, "deadlineAt", now.plusDays(deadlineDays));
        ReflectionTestUtils.setField(recruitment, "activityAt", now.plusDays(activityDays));

        assertEquals(expected, RecruitmentResponseDto.from(recruitment, RecruitmentParticipationView.NONE, false, LocalDateTime.now(ZoneId.of("Asia/Seoul")), hashIdsUtils.encode(1L)).isJoinable());
        assertEquals(expected, RecruitmentDetailResponseDto.from(recruitment, RecruitmentParticipationView.NONE, null, false, LocalDateTime.now(ZoneId.of("Asia/Seoul")), hashIdsUtils.encode(1L))
                .isJoinable());
    }

    @Test
    void ownStatusResponsesSerializeOneEnumAndBooleanJoinability() {
        Recruitments recruitment = recruitment(user(1L));
        RecruitmentParticipants participant = participant(recruitment, RecruitmentParticipationView.LEFT);
        RecruitmentLeaveResponseDto leave = RecruitmentLeaveResponseDto.from(participant);
        assertEquals(RecruitmentParticipationView.LEFT, leave.getParticipating());
        assertEquals(participant.getLeftAt(), leave.getLeftAt());
        JsonMapper mapper = JsonMapper.builder().build();

        List<Object> responses = List.of(
                RecruitmentResponseDto.from(recruitment, RecruitmentParticipationView.LEFT, false, LocalDateTime.now(ZoneId.of("Asia/Seoul")), hashIdsUtils.encode(1L)),
                RecruitmentDetailResponseDto.from(recruitment, RecruitmentParticipationView.LEFT, null, false, LocalDateTime.now(ZoneId.of("Asia/Seoul")), hashIdsUtils.encode(1L)), leave);
        for (Object response : responses) {
            Map<?, ?> json = mapper.readValue(mapper.writeValueAsString(response), Map.class);
            assertEquals("LEFT", json.get("participating"));
            assertEquals(false, json.get("joinable"));
            assertFalse(json.containsKey("mine"));
            assertFalse(json.containsKey("participantStatus"));
        }
    }

    private RecruitmentParticipants participant(Recruitments recruitment, RecruitmentParticipationView view) {
        if (view == RecruitmentParticipationView.NONE) {
            return null;
        }
        if (view == RecruitmentParticipationView.MINE) {
            return RecruitmentParticipants.createHost(recruitment, viewer, now.minusDays(1));
        }
        RecruitmentParticipants participant = RecruitmentParticipants.joinAsMember(recruitment, viewer, now.minusDays(1));
        if (view == RecruitmentParticipationView.LEFT) {
            participant.leave(now.minusMinutes(1));
        } else if (view == RecruitmentParticipationView.REMOVED) {
            participant.remove("제외 사유", now.minusMinutes(1));
        }
        return participant;
    }

    private void stubDetail(Recruitments recruitment, RecruitmentParticipants participant,
                            boolean bookmarked, boolean blockedByAuthor) {
        var row = mock(RecruitmentsRepository.RecruitmentDetailRow.class);
        when(row.getRecruitment()).thenReturn(recruitment);
        when(row.getParticipantStatus()).thenReturn(participant == null ? null : participant.getStatus());
        when(row.getRemovalReason()).thenReturn(participant == null ? null : participant.getRemovalReason());
        when(row.isBookmarked()).thenReturn(bookmarked);
        when(row.isBlockedByAuthor()).thenReturn(blockedByAuthor);
        when(recruitments.findVisibleDetail(2L, recruitment.getPublicId(), RecruitmentVisibility.VISIBLE))
                .thenReturn(Optional.of(row));
    }

    private Recruitments recruitment(Users author) {
        Recruitments recruitment = Recruitments.builder().author(author).title("모집글")
                .category(RecruitmentCategory.GROUP_BUY).status(RecruitmentStatus.OPEN)
                .visibility(RecruitmentVisibility.VISIBLE).nowParticipants(3).maxParticipants(5)
                .priceType(RecruitmentPriceType.SPLIT).amount(20000)
                .deadlineAt(now.plusDays(1)).activityAt(now.plusDays(2)).build();
        ReflectionTestUtils.setField(recruitment, "id", 11L);
        ReflectionTestUtils.setField(recruitment, "publicId", postUuid(11));
        return recruitment;
    }

    private Users user(Long id) {
        Users user = Users.builder().nickname("사용자" + id).build();
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
