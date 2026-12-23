package com.irummate.domain.chat.service;

import com.irummate.domain.chat.entity.ChatRoom;
import com.irummate.domain.chat.repository.ChatMessageRepository;
import com.irummate.domain.chat.repository.ChatRoomMemberRepository;
import com.irummate.domain.chat.repository.ChatRoomRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.Mockito.*;

class RecruitmentChatRoomServiceTest {

    @Test
    void banRevokesAllRecruitmentMembershipsWithoutClosingOtherRooms() {
        ChatRoomRepository rooms = mock(ChatRoomRepository.class);
        ChatRoomMemberRepository members = mock(ChatRoomMemberRepository.class);
        ChatSocketSessions sockets = mock(ChatSocketSessions.class);
        RecruitmentChatRoomService service = new RecruitmentChatRoomService(rooms, members,
                mock(ChatMessageRepository.class), sockets);
        LocalDateTime now = LocalDateTime.of(2026, 12, 3, 15, 0);
        ChatRoom room = mock(ChatRoom.class);
        when(room.getId()).thenReturn(11L);
        when(rooms.findRecruitmentRoomsForMemberForUpdate(1L)).thenReturn(List.of(room));
        when(members.leaveRoom(11L, 1L, now)).thenReturn(1);

        service.leaveAllRecruitmentRooms(1L, now);

        verify(members).leaveRoom(11L, 1L, now);
        verify(sockets).revokeMembership(11L, 1L);
        verify(room, never()).close();
    }

    @Test
    void revokesSocketAccessOnlyWhenTheWithdrawingMemberActuallyLeaves() {
        ChatRoomRepository rooms = mock(ChatRoomRepository.class);
        ChatRoomMemberRepository members = mock(ChatRoomMemberRepository.class);
        ChatSocketSessions sockets = mock(ChatSocketSessions.class);
        RecruitmentChatRoomService service =
                new RecruitmentChatRoomService(rooms, members, mock(ChatMessageRepository.class), sockets);
        LocalDateTime now = LocalDateTime.of(2026, 12, 3, 15, 0);
        ChatRoom activeMembership = mock(ChatRoom.class);
        ChatRoom alreadyLeft = mock(ChatRoom.class);
        when(activeMembership.getId()).thenReturn(11L);
        when(alreadyLeft.getId()).thenReturn(12L);
        when(rooms.findStartedRecruitmentRoomsForUpdate(1L, now)).thenReturn(List.of(activeMembership, alreadyLeft));
        when(members.leaveRoom(11L, 1L, now)).thenReturn(1);

        service.leaveStartedRooms(1L, now);

        verify(members).leaveRoom(11L, 1L, now);
        verify(members).leaveRoom(12L, 1L, now);
        verify(sockets).revokeMembership(11L, 1L);
        verifyNoMoreInteractions(sockets);
        verify(activeMembership, never()).close();
        verify(alreadyLeft, never()).close();
    }
}
