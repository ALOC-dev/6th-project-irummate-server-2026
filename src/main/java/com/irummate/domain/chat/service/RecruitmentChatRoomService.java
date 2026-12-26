package com.irummate.domain.chat.service;

import com.irummate.domain.chat.entity.ChatRoom;
import com.irummate.domain.chat.entity.ChatRoomMember;
import com.irummate.domain.chat.repository.ChatMessageRepository;
import com.irummate.domain.chat.repository.ChatRoomMemberRepository;
import com.irummate.domain.chat.repository.ChatRoomRepository;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.domain.user.entity.Users;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class RecruitmentChatRoomService {

    private final ChatRoomRepository rooms;
    private final ChatRoomMemberRepository members;
    private final ChatMessageRepository messages;
    private final ChatSocketSessions sockets;

    public void create(Recruitments recruitment, Users host, LocalDateTime now) {
        ChatRoom room = rooms.save(ChatRoom.forRecruitment(recruitment));
        members.save(ChatRoomMember.join(room, host, now));
    }

    public void join(Long recruitmentId, Users user, LocalDateTime now) {
        ChatRoom room = lockRoom(recruitmentId);
        Long cursor = messages.findLastMessageId(room.getId()).orElse(null);
        members.save(ChatRoomMember.join(room, user, now, cursor));
    }

    public void leave(Long recruitmentId, Long userId, LocalDateTime now) {
        ChatRoom room = lockRoom(recruitmentId);
        if (!leaveMember(room, userId, now)) {
            throw new BusinessException(ErrorCode.NOT_CHAT_PARTICIPANT);
        }
    }

    // 탈퇴는 단체방이나 멤버십이 생성되기 전의 모집글도 정리할 수 있어야 한다.
    public void leaveIfPresent(Long recruitmentId, Long userId, LocalDateTime now) {
        rooms.findByRecruitmentIdForUpdate(recruitmentId).ifPresent(room -> leaveMember(room, userId, now));
    }

    // 활동 시작 이후에는 방 상태 대신 탈퇴자의 멤버십만 변경한다.
    public void leaveStartedRooms(Long userId, LocalDateTime now) {
        rooms.findStartedRecruitmentRoomsForUpdate(userId, now)
                .forEach(room -> leaveMember(room, userId, now));
    }

    public void leaveAllRecruitmentRooms(Long userId, LocalDateTime now) {
        rooms.findRecruitmentRoomsForMemberForUpdate(userId)
                .forEach(room -> leaveMember(room, userId, now));
    }

    private boolean leaveMember(ChatRoom room, Long userId, LocalDateTime now) {
        if (members.leaveRoom(room.getId(), userId, now) != 1) {
            return false;
        }
        sockets.revokeMembership(room.getId(), userId);
        return true;
    }

    public void reschedule(Long recruitmentId, LocalDateTime activityAt) {
        lockRoom(recruitmentId).rescheduleRecruitment(activityAt);
    }

    public void close(Long recruitmentId) {
        lockRoom(recruitmentId).close();
    }

    public void closeIfPresent(Long recruitmentId) {
        rooms.findByRecruitmentIdForUpdate(recruitmentId).ifPresent(ChatRoom::close);
    }

    private ChatRoom lockRoom(Long recruitmentId) {
        return rooms.findByRecruitmentIdForUpdate(recruitmentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHAT_ROOM_NOT_FOUND));
    }
}
