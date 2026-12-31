package com.irummate.chat;

import com.irummate.domain.chat.dto.ChatReadResult;
import com.irummate.domain.chat.dto.ChatRoomLastMessageDto;
import com.irummate.domain.chat.dto.ChatRoomListItemDto;
import com.irummate.domain.chat.dto.ChatRoomResponseDto;
import com.irummate.domain.chat.entity.ChatRoomStatus;
import com.irummate.domain.chat.entity.ChatRoom;
import com.irummate.domain.chat.entity.ChatRoomType;
import com.irummate.domain.chat.repository.ChatMessageRepository;
import com.irummate.domain.chat.repository.ChatRoomMemberRepository;
import com.irummate.domain.chat.repository.ChatRoomRepository;
import com.irummate.domain.chat.service.ChatRoomAccessService;
import com.irummate.domain.chat.service.ChatService;
import com.irummate.domain.matching.dto.MatchingPeriod;
import com.irummate.domain.matching.entity.MatchStatus;
import com.irummate.domain.matching.entity.MatchRequests;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.matching.service.MatchingPeriodProvider;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.domain.block.service.UserBlockService;
import com.irummate.global.moderation.ContentModerationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class ChatServiceTest {

    @Mock
    private ChatRoomRepository chatRoomRepository;

    @Mock
    private ChatRoomAccessService chatRoomAccessService;

    @Mock
    private ChatRoomMemberRepository chatRoomMemberRepository;

    @Mock
    private ChatMessageRepository chatMessageRepository;

    @Mock
    private UsersRepository usersRepository;

    @Mock
    private MatchRepository matchRepository;

    @Mock
    private MatchingPeriodProvider matchingPeriodProvider;

    @Mock
    private HashIdsUtils hashIdsUtils;

    @Mock
    private NotificationService notifications;
    @Mock private UserBlockService userBlocks;
    @Spy private ContentModerationService contentModerationService = new ContentModerationService();

    @Mock
    private Clock clock;

    @InjectMocks
    private ChatService chatService;

    @Test
    void getChatRoomsSortsByLastMessageTimeAndPlacesEmptyRoomsLast() {
        Long userId = 1L;
        givenActiveUser(userId);
        givenTime(LocalDateTime.of(2026, 9, 24, 10, 0));
        List<ChatRoomListItemDto> roomItems = List.of(
                partner(1L, 11L),
                partner(4L, 14L),
                partner(2L, 12L),
                partner(3L, 13L)
        );
        LocalDateTime older = LocalDateTime.of(2026, 9, 24, 10, 0);
        LocalDateTime newer = older.plusMinutes(10);

        when(matchingPeriodProvider.getRequired())
                .thenReturn(new MatchingPeriod(older.minusDays(1), older, older.plusDays(1)));
        when(chatRoomRepository.findRoomListItemsByUserId(userId)).thenReturn(roomItems);
        when(chatMessageRepository.findLastMessagesByRoomIds(List.of(1L, 4L, 2L, 3L)))
                .thenReturn(List.of(
                        new ChatRoomLastMessageDto(1L, "old", older),
                        new ChatRoomLastMessageDto(2L, "new", newer)
                ));
        when(chatMessageRepository.countUnreadByRoomIds(List.of(1L, 4L, 2L, 3L), userId))
                .thenReturn(List.of());
        when(hashIdsUtils.encode(11L)).thenReturn("user11");
        when(hashIdsUtils.encode(12L)).thenReturn("user12");
        when(hashIdsUtils.encode(13L)).thenReturn("user13");
        when(hashIdsUtils.encode(14L)).thenReturn("user14");

        List<ChatRoomResponseDto> rooms = chatService.getChatRooms(userId).getRooms();

        assertThat(rooms)
                .extracting(ChatRoomResponseDto::getRoomId)
                .containsExactly(2L, 1L, 4L, 3L);
    }

    @ParameterizedTest
    @CsvSource({"2026-09-24T09:59:59, false", "2026-09-24T10:00:00, true",
            "2026-09-24T10:59:59, true", "2026-09-24T11:00:00, false"})
    void matchingRoomListUsesPeriodOnceForAllRooms(String time, boolean canConfirm) {
        LocalDateTime start = LocalDateTime.of(2026, 9, 24, 10, 0);
        givenTime(LocalDateTime.parse(time));
        givenActiveUser(1L);
        when(chatRoomRepository.findRoomListItemsByUserId(1L))
                .thenReturn(List.of(partner(1L, 11L), partner(2L, 12L)));
        when(matchingPeriodProvider.getRequired())
                .thenReturn(new MatchingPeriod(start.minusDays(1), start, start.plusHours(1)));

        assertThat(chatService.getChatRooms(1L).getRooms())
                .extracting(ChatRoomResponseDto::getCanConfirm)
                .containsExactly(canConfirm, canConfirm);
        verify(matchingPeriodProvider).getRequired();
    }

    @Test
    void matchingRoomListStillLoadsWhenMatchingPeriodIsMissing() {
        givenTime(LocalDateTime.of(2026, 9, 24, 10, 0));
        givenActiveUser(1L);
        when(chatRoomRepository.findRoomListItemsByUserId(1L)).thenReturn(List.of(partner(1L, 11L)));
        when(matchingPeriodProvider.getRequired()).thenThrow(new BusinessException(ErrorCode.MATCH_DATE_NOT_FOUND));

        assertThat(chatService.getChatRooms(1L).getRooms())
                .extracting(ChatRoomResponseDto::getCanConfirm)
                .containsExactly(false);
    }

    @Test
    void recruitmentRoomListClosesAtTheExactDeadline() {
        LocalDateTime now = LocalDateTime.of(2026, 9, 24, 10, 0);
        givenTime(now);
        givenActiveUser(1L);
        when(chatRoomRepository.findRoomListItemsByUserId(1L)).thenReturn(List.of(
                recruitmentRoom(2L, now), recruitmentRoom(1L, now.plusSeconds(1))));

        var rooms = chatService.getChatRooms(1L).getRooms();
        assertThat(rooms.getFirst().getRoomId()).isEqualTo(2L);
        assertThat(rooms.getFirst().getRecruitment().recruitmentId()).isEqualTo(new UUID(1L, 2L));
        assertThat(rooms)
                .extracting(ChatRoomResponseDto::getStatus)
                .containsExactly(ChatRoomStatus.CLOSED, ChatRoomStatus.OPEN);
        verifyNoInteractions(matchingPeriodProvider);
    }

    @Test
    void markMessagesAsReadAdvancesCursorAndBuildsReadEvent() {
        Long roomId = 7L;
        Long userId = 2L;

        givenActiveUser(userId);
        ChatRoom room = readRoom();
        when(chatRoomRepository.findById(7L)).thenReturn(Optional.of(room));
        when(chatMessageRepository.existsByIdAndRoom_Id(105L, roomId)).thenReturn(true);
        when(chatRoomMemberRepository.advanceReadCursor(roomId, userId, 105L)).thenReturn(1);
        when(hashIdsUtils.encode(userId)).thenReturn("hashed-reader");

        ChatReadResult result = chatService.markMessagesAsRead(roomId, userId, 105L);

        assertThat(result.response().getSuccess()).isTrue();
        assertThat(result.event()).isNotNull();
        assertThat(result.event().getType().name()).isEqualTo("READ");
        assertThat(result.event().getRoomId()).isEqualTo(roomId);
        assertThat(result.event().getReaderId()).isEqualTo("hashed-reader");
        assertThat(result.event().getLastReadMessageId()).isEqualTo(105L);
        verify(chatRoomAccessService).requireCurrentMember(roomId, userId);
        verify(chatRoomMemberRepository).advanceReadCursor(roomId, userId, 105L);
    }

    @Test
    void markMessagesAsReadDoesNotBuildEventWhenCursorDoesNotAdvance() {
        Long roomId = 7L;
        Long userId = 2L;

        givenActiveUser(userId);
        ChatRoom room = readRoom();
        when(chatRoomRepository.findById(7L)).thenReturn(Optional.of(room));
        when(chatMessageRepository.existsByIdAndRoom_Id(105L, roomId)).thenReturn(true);

        ChatReadResult result = chatService.markMessagesAsRead(roomId, userId, 105L);

        assertThat(result.response().getSuccess()).isTrue();
        assertThat(result.event()).isNull();
    }

    @Test
    void markMessagesAsReadRejectsMessageOutsideTheRoom() {
        givenActiveUser(2L);
        ChatRoom room = readRoom();
        when(chatRoomRepository.findById(7L)).thenReturn(Optional.of(room));

        assertThatThrownBy(() -> chatService.markMessagesAsRead(7L, 2L, 105L))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        verify(chatRoomMemberRepository, never()).advanceReadCursor(anyLong(), anyLong(), anyLong());
    }

    @Test void markMessagesAsReadRejectsBlockedMatchUsers() {
        givenActiveUser(2L);
        ChatRoom room = mock(ChatRoom.class); MatchRequests request = mock(MatchRequests.class); Users low = mock(Users.class), high = mock(Users.class);
        when(room.getType()).thenReturn(ChatRoomType.MATCH); when(room.getMatchRequest()).thenReturn(request); when(request.getUserLow()).thenReturn(low); when(request.getUserHigh()).thenReturn(high);
        when(low.getId()).thenReturn(1L); when(high.getId()).thenReturn(2L); when(chatRoomRepository.findById(7L)).thenReturn(Optional.of(room));
        doThrow(new BusinessException(ErrorCode.USER_BLOCKED)).when(userBlocks).validateNotBlocked(1L, 2L);
        assertThatThrownBy(() -> chatService.markMessagesAsRead(7L, 2L, 105L)).isInstanceOf(BusinessException.class);
    }

    @Test
    void sendMessageRejectsClosedRoomWithChatRoomClosedError() {
        MatchRequests matchRequest = MatchRequests.builder()
                .id(10L)
                .build();
        ChatRoom room = ChatRoom.forMatch(matchRequest);
        room.close();
        when(chatRoomRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(room));
        Users sender = Users.builder().oauthId("sender").build();
        when(usersRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(sender));
        givenTime(LocalDateTime.of(2026, 9, 24, 10, 0));

        assertThatThrownBy(() -> chatService.sendMessage(7L, 2L, "hello"))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CHAT_ROOM_CLOSED));
    }

    @Test
    void activeAdminCannotAccessTheChatRoomList() {
        Users admin = mock(Users.class);
        when(usersRepository.findById(2L)).thenReturn(Optional.of(admin));
        when(admin.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(admin.getRole()).thenReturn(UserRole.ADMIN);

        assertThatThrownBy(() -> chatService.getChatRooms(2L))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private void givenActiveUser(Long userId) {
        Users user = mock(Users.class);
        when(usersRepository.findById(userId)).thenReturn(Optional.of(user));
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(user.getRole()).thenReturn(UserRole.USER);
    }

    private ChatRoomListItemDto partner(Long roomId, Long partnerId) {
        return new ChatRoomListItemDto(
                roomId,
                ChatRoomType.MATCH,
                partnerId,
                "partner-" + partnerId,
                null,
                ChatRoomStatus.OPEN,
                null,
                MatchStatus.HEART,
                MatchStatus.HEART,
                null, null, null, null, false
        );
    }

    private ChatRoomListItemDto recruitmentRoom(Long roomId, LocalDateTime closeAt) {
        return new ChatRoomListItemDto(roomId, ChatRoomType.RECRUITMENT, null, null, null,
                ChatRoomStatus.OPEN, closeAt, null, null, new UUID(1L, roomId), "Group room", null, 2, false);
    }

    private void givenTime(LocalDateTime time) {
        ZoneId zone = ZoneId.of("Asia/Seoul");
        when(clock.getZone()).thenReturn(zone);
        when(clock.instant()).thenReturn(time.atZone(zone).toInstant());
    }
    private ChatRoom readRoom() { ChatRoom room=mock(ChatRoom.class); when(room.getType()).thenReturn(ChatRoomType.RECRUITMENT); return room; }
}
