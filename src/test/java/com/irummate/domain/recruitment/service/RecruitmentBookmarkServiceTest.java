package com.irummate.domain.recruitment.service;

import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.recruitment.dto.RecruitmentParticipationView;
import com.irummate.domain.recruitment.entity.*;
import com.irummate.domain.recruitment.repository.RecruitmentBookmarksRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.domain.user.entity.Users;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static com.irummate.domain.recruitment.RecruitmentTestIds.postUuid;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecruitmentBookmarkServiceTest {
    private final RecruitmentBookmarksRepository bookmarks = mock(RecruitmentBookmarksRepository.class);
    private final RecruitmentsRepository recruitments = mock(RecruitmentsRepository.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final HashIdsUtils hashIdsUtils = new HashIdsUtils("test-salt", "8");
    private final UserBlockService userBlockService = mock(UserBlockService.class);
    private final RecruitmentBookmarkService service = new RecruitmentBookmarkService(bookmarks, recruitments, users, Clock.system(ZoneId.of("Asia/Seoul")), hashIdsUtils, userBlockService);
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul")).withNano(123456000);

    @Test
    void nextCursorUsesLastReturnedBookmarkInsteadOfPostOrLookaheadRow() {
        var rows = List.of(row(103L, 901L, 1L, null), row(102L, 902L, 1L, null), row(101L, 903L, 1L, null));
        when(bookmarks.findMyBookmarks(2L, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 3)))
                .thenReturn(rows);

        var response = service.getMyBookmarks(2L, null, null, 2);

        assertEquals(List.of(postUuid(901), postUuid(902)), response.getItems().stream().map(item -> item.getRecruitmentId()).toList());
        assertTrue(response.getItems().stream().allMatch(item -> item.isBookmarked()));
        assertEquals(List.of(hashIdsUtils.encode(1L), hashIdsUtils.encode(1L)),
                response.getItems().stream().map(item -> item.getAuthorId()).toList());
        assertTrue(response.isHasNext());
        assertEquals(102L, response.getNextCursor().getId());
        assertEquals(now, response.getNextCursor().getBookmarkedAt());
    }

    @Test
    void participationStatesAndJoinabilityUseExistingListRules() {
        var rows = List.of(row(105L, 901L, 2L, RecruitmentParticipantStatus.JOINED),
                row(104L, 902L, 1L, RecruitmentParticipantStatus.JOINED),
                row(103L, 903L, 1L, RecruitmentParticipantStatus.LEFT),
                row(102L, 904L, 1L, RecruitmentParticipantStatus.REMOVED),
                row(101L, 905L, 1L, null));
        when(bookmarks.findMyBookmarks(2L, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 6)))
                .thenReturn(rows);

        var response = service.getMyBookmarks(2L, null, null, 5);

        assertEquals(List.of(RecruitmentParticipationView.MINE, RecruitmentParticipationView.JOINED,
                        RecruitmentParticipationView.LEFT, RecruitmentParticipationView.REMOVED, RecruitmentParticipationView.NONE),
                response.getItems().stream().map(item -> item.getParticipating()).toList());
        assertEquals(List.of(false, false, false, false, true),
                response.getItems().stream().map(item -> item.isJoinable()).toList());
        assertFalse(response.isHasNext());
        assertNull(response.getNextCursor());
    }

    @Test
    void emptyResultForwardsCursorWithoutOffsetAndHasNoNextCursor() {
        when(bookmarks.findMyBookmarks(2L, RecruitmentVisibility.VISIBLE, now, 100L, PageRequest.of(0, 51)))
                .thenReturn(List.of());

        var response = service.getMyBookmarks(2L, now, 100L, 50);

        assertTrue(response.getItems().isEmpty());
        assertFalse(response.isHasNext());
        assertNull(response.getNextCursor());
        verify(bookmarks).findMyBookmarks(2L, RecruitmentVisibility.VISIBLE, now, 100L, PageRequest.of(0, 51));
    }

    @Test
    void bookmarkMasksBannedAuthorAndPreventsJoining() {
        var bannedRow = row(103L, 901L, 1L, null);
        when(bannedRow.isAuthorBanned()).thenReturn(true);
        when(bannedRow.getAuthorNickname()).thenReturn("기존 닉네임");
        when(bannedRow.getAuthorProfileImageUrl()).thenReturn("https://example.com/profile.png");
        when(bookmarks.findMyBookmarks(2L, RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 11)))
                .thenReturn(List.of(bannedRow));
        var response = service.getMyBookmarks(2L, null, null, 10).getItems().getFirst();
        assertEquals("제재된 사용자", response.getAuthorNickname());
        assertNull(response.getAuthorId());
        assertNull(response.getAuthorProfileImageUrl());
        assertFalse(response.isJoinable());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 51, 100000})
    void invalidListSizeIsRejectedBeforeQuerying(int size) {
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.getMyBookmarks(2L, null, null, size)).getErrorCode());
        verifyNoInteractions(bookmarks, recruitments, users);
    }

    @ParameterizedTest
    @CsvSource({"true,false,1", "false,true,1", "true,true,0", "true,true,-1"})
    void incompleteOrInvalidListCursorIsRejected(boolean hasTime, boolean hasId, long id) {
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.getMyBookmarks(2L, hasTime ? now : null, hasId ? id : null, 10)).getErrorCode());
        verifyNoInteractions(bookmarks, recruitments, users);
    }

    private RecruitmentBookmarksRepository.RecruitmentBookmarkRow row(
            Long bookmarkId, Long postId, Long authorId, RecruitmentParticipantStatus status
    ) {
        Users author = Users.builder().nickname("작성자").build();
        ReflectionTestUtils.setField(author, "id", authorId);
        Recruitments recruitment = Recruitments.builder().publicId(postUuid(postId)).author(author).title("즐겨찾기 모집글")
                .category(RecruitmentCategory.MEAL).status(RecruitmentStatus.OPEN)
                .visibility(RecruitmentVisibility.VISIBLE).nowParticipants(1).maxParticipants(3)
                .createdAt(now.minusDays(1)).deadlineAt(now.plusDays(1)).activityAt(now.plusDays(2)).build();
        ReflectionTestUtils.setField(recruitment, "id", postId);
        var row = mock(RecruitmentBookmarksRepository.RecruitmentBookmarkRow.class);
        when(row.getBookmarkId()).thenReturn(bookmarkId);
        when(row.getBookmarkedAt()).thenReturn(now);
        when(row.getRecruitment()).thenReturn(recruitment);
        when(row.getAuthorId()).thenReturn(authorId);
        when(row.getAuthorNickname()).thenReturn("작성자");
        when(row.getParticipantStatus()).thenReturn(status);
        return row;
    }

    @Test
    void repeatedRegistrationSucceedsWithoutLockingPost() {
        Recruitments recruitment = mock(Recruitments.class);
        Users author = mock(Users.class);
        when(author.getId()).thenReturn(1L);
        when(recruitment.getAuthor()).thenReturn(author);
        when(recruitment.isVisible()).thenReturn(true);
        when(users.existsById(2L)).thenReturn(true);
        when(recruitments.findByPublicId(postUuid(11))).thenReturn(Optional.of(recruitment));
        when(recruitment.getId()).thenReturn(11L);
        when(bookmarks.insertIfAbsent(eq(2L), eq(11L), any())).thenReturn(1, 0);

        assertDoesNotThrow(() -> service.addBookmark(2L, postUuid(11)));
        assertDoesNotThrow(() -> service.addBookmark(2L, postUuid(11)));

        verify(recruitments, times(2)).findByPublicId(postUuid(11));
        verify(recruitments, never()).findByPublicIdForUpdate(any());
        verify(bookmarks, times(2)).insertIfAbsent(eq(2L), eq(11L), any());
    }

    @Test
    void hiddenAndMissingPostsReturnSameErrorWithoutInserting() {
        Recruitments hidden = mock(Recruitments.class);
        when(users.existsById(2L)).thenReturn(true);
        when(recruitments.findByPublicId(postUuid(11))).thenReturn(Optional.of(hidden));

        assertEquals(ErrorCode.RECRUITMENT_NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.addBookmark(2L, postUuid(11))).getErrorCode());
        assertEquals(ErrorCode.RECRUITMENT_NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.addBookmark(2L, postUuid(99))).getErrorCode());
        verifyNoInteractions(bookmarks);
    }

    @Test
    void blockedAuthorsPostCannotBeBookmarked() {
        Recruitments recruitment = mock(Recruitments.class);
        Users author = mock(Users.class);
        when(author.getId()).thenReturn(1L);
        when(recruitment.getAuthor()).thenReturn(author);
        when(recruitment.isVisible()).thenReturn(true);
        when(users.existsById(2L)).thenReturn(true);
        when(recruitments.findByPublicId(postUuid(11))).thenReturn(Optional.of(recruitment));
        when(userBlockService.isBlockedBy(2L, 1L)).thenReturn(true);

        assertEquals(ErrorCode.RECRUITMENT_NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.addBookmark(2L, postUuid(11))).getErrorCode());
        verifyNoInteractions(bookmarks);
    }

    @Test
    void missingUserCannotRegisterBookmark() {
        assertEquals(ErrorCode.USER_NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.addBookmark(2L, postUuid(11))).getErrorCode());
        verifyNoInteractions(recruitments, bookmarks);
    }

    @Test
    void removalSucceedsWithoutCheckingHiddenOrMissingPost() {
        when(bookmarks.deleteBookmark(2L, postUuid(11))).thenReturn(1, 0);

        assertDoesNotThrow(() -> service.removeBookmark(2L, postUuid(11)));
        assertDoesNotThrow(() -> service.removeBookmark(2L, postUuid(11)));

        verify(bookmarks, times(2)).deleteBookmark(2L, postUuid(11));
        verifyNoInteractions(recruitments, users);
    }

    @Test
    void invalidIdsAreRejectedBeforeQuerying() {
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.addBookmark(null, postUuid(11))).getErrorCode());
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.addBookmark(2L, null)).getErrorCode());
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.removeBookmark(-1L, postUuid(11))).getErrorCode());
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.removeBookmark(2L, null)).getErrorCode());
        verifyNoInteractions(bookmarks, recruitments, users);
    }
}
