package com.irummate.domain.recruitment.service;

import com.irummate.domain.chat.service.RecruitmentChatRoomService;
import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.RecruitmentParticipants;
import com.irummate.domain.recruitment.entity.RecruitmentStatus;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class RecruitmentAccountCleanupService {

    private static final String BAN_REMOVAL_REASON = "관리자 조치로 참여가 취소되었습니다.";

    private final RecruitmentsRepository recruitments;
    private final RecruitmentParticipantsRepository participants;
    private final RecruitmentChatRoomService chatRooms;
    private final RecruitmentNotificationService notifications;
    private final Clock clock;

    public void withdraw(Long userId) {
        cleanup(userId, false);
    }

    public void ban(Long userId) {
        cleanup(userId, true);
    }

    // 탈퇴와 제재는 같은 순서로 모집글을 잠그되 취소·제외 사유와 채팅 정리 범위는 구분한다.
    private void cleanup(Long userId, boolean banned) {
        LocalDateTime requestedAt = LocalDateTime.now(clock);
        List<RecruitmentStatus> activeStatuses = List.of(RecruitmentStatus.OPEN, RecruitmentStatus.CLOSED);
        List<Recruitments> locked = banned
                ? recruitments.findBeforeActivityForAccountCleanup(userId, requestedAt, activeStatuses)
                : recruitments.findForWithdrawal(userId, requestedAt, activeStatuses);
        // 잠금 획득 후 시각과 상태를 확인해 기존 취소·참여 정리 범위를 유지한다.
        LocalDateTime now = LocalDateTime.now(clock);
        List<Recruitments> affected = locked.stream()
                .filter(recruitment -> recruitment.getActivityAt().isAfter(now))
                .filter(recruitment -> activeStatuses.contains(recruitment.getStatus())
                        || (recruitment.getAuthor().getId().equals(userId)
                        && recruitment.getStatus() == RecruitmentStatus.CANCELLED
                        && recruitment.isVisible()))
                .toList();

        // 이미 시작된 글, 종료·취소·숨김 글도 작성자 탈퇴 시 원본을 제거한다.
        // 기존 취소 대상 확인 이후에 숨김 처리해 취소 알림과 방 정리 조건을 유지한다.
        if (!banned) {
            var authored = locked.stream()
                    .filter(recruitment -> recruitment.getAuthor().getId().equals(userId))
                    .toList();
            authored.forEach(Recruitments::removeAuthorContent);
            if (!authored.isEmpty()) {
                notifications.redactAuthorContent(userId, authored.stream().map(Recruitments::getPublicId).toList());
            }
        }
        List<Long> joinedIds = affected.stream()
                .filter(recruitment -> !recruitment.getAuthor().getId().equals(userId))
                .map(Recruitments::getId)
                .toList();

        // 모집글 잠금을 잡은 뒤 참여 상태를 다시 읽어 중복 차감을 방지한다.
        Map<Long, RecruitmentParticipants> joined = joinedIds.isEmpty() ? Map.of()
                : participants.findAllByUser_IdAndStatusAndRecruitment_IdIn(
                                userId, RecruitmentParticipantStatus.JOINED, joinedIds).stream()
                        .collect(Collectors.toMap(participant -> participant.getRecruitment().getId(), Function.identity()));

        for (Recruitments recruitment : affected) {
            if (recruitment.getAuthor().getId().equals(userId)) {
                boolean newlyCancelled = banned
                        ? recruitment.cancelForAuthorBan(now)
                        : recruitment.cancelForAuthorWithdrawal(now);
                chatRooms.closeIfPresent(recruitment.getId());
                if (newlyCancelled) {
                    notifications.cancelled(recruitment);
                }
                continue;
            }

            RecruitmentParticipants participant = joined.get(recruitment.getId());
            if (participant == null) {
                continue;
            }

            if (banned) {
                participant.remove(BAN_REMOVAL_REASON, now);
            } else {
                participant.leave(now);
                chatRooms.leaveIfPresent(recruitment.getId(), userId, now);
            }
            RecruitmentStatus previousStatus = recruitment.getStatus();
            recruitment.decreaseParticipants(now);
            if (previousStatus == RecruitmentStatus.CLOSED && recruitment.getStatus() == RecruitmentStatus.OPEN) {
                notifications.reopenedAfterLeave(recruitment, userId);
            }
        }
        if (banned) {
            // 제재 해제 후에도 기존 단체방으로 자동 복귀하지 않게 모든 모집방 멤버십을 종료한다.
            chatRooms.leaveAllRecruitmentRooms(userId, now);
        } else {
            chatRooms.leaveStartedRooms(userId, now);
        }
    }
}
