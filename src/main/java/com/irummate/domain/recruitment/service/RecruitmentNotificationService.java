package com.irummate.domain.recruitment.service;

import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.recruitment.entity.RecruitmentHiddenReason;
import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RecruitmentNotificationService {

    private final RecruitmentParticipantsRepository participants;
    private final NotificationService notifications;

    // 작성자 탈퇴 시 기존 알림함과 저장된 푸시의 모집글 제목만 제거한다.
    public void redactAuthorContent(long userId, List<UUID> recruitmentIds) {
        notifications.redactRecruitmentContent(userId, recruitmentIds.stream().map(UUID::toString).toList(),
                Recruitments.WITHDRAWN_TITLE);
    }

    public void redactHiddenPost(Recruitments recruitment) {
        notifications.redactRecruitmentContent(recruitment.getAuthor().getId(),
                List.of(recruitment.getPublicId().toString()), Recruitments.HIDDEN_TITLE);
    }

    // 정원이 찬 경우에도 새 참여와 정원 충족을 알림 한 건으로 전달
    public void participantJoined(Recruitments recruitment, long participantId, boolean full) {
        String title = full ? "모집 정원이 찼어요" : "새 참가자가 들어왔어요";
        publish(recruitment, "RECRUITMENT_PARTICIPANT_JOINED", Long.toString(participantId),
                title, List.of(recruitment.getAuthor().getId()), null);
    }

    // 작성자가 제외 처리한 참가자에게 결과를 전달
    public void participantRemoved(Recruitments recruitment, long participantId) {
        publish(recruitment, "RECRUITMENT_PARTICIPANT_REMOVED", Long.toString(participantId),
                "모집 참여가 취소됐어요", List.of(participantId), null);
    }

    // 참가자 나가기로 모집이 다시 열린 경우 작성자에게 전달
    public void reopenedAfterLeave(Recruitments recruitment, long participantId) {
        publish(recruitment, "RECRUITMENT_REOPENED", Long.toString(participantId),
                "빈자리가 생겨 모집이 다시 열렸어요", List.of(recruitment.getAuthor().getId()), null);
    }

    // 활동이 취소되면 현재 참여 중인 참가자에게 한 번에 전달
    public void cancelled(Recruitments recruitment) {
        publish(recruitment, "RECRUITMENT_CANCELLED", null, "활동이 취소됐어요",
                joinedMemberIds(recruitment), null);
    }

    // 같은 모집글에서 여러 번 수정할 수 있으므로 변경 건마다 별도의 키 사용
    public void activityDetailsChanged(Recruitments recruitment) {
        publish(recruitment, "RECRUITMENT_ACTIVITY_UPDATED", UUID.randomUUID().toString(),
                "활동 정보가 변경됐어요", joinedMemberIds(recruitment), null);
    }

    // 작성자와 참가자가 같은 리마인드를 받도록 하고 활동 시작 시 푸시 만료
    public void remindActivity(Recruitments recruitment, OffsetDateTime startsAt) {
        var recipients = participants.findJoinedUserIds(recruitment.getId(), RecruitmentParticipantStatus.JOINED);
        publish(recruitment, "RECRUITMENT_ACTIVITY_REMINDER", recruitment.getActivityAt().toString(),
                "활동이 곧 시작돼요", recipients, startsAt);
    }

    // 직접 수정하거나 취소한 작성자를 빼고 현재 참가자만 조회
    private List<Long> joinedMemberIds(Recruitments recruitment) {
        Long authorId = recruitment.getAuthor().getId();
        return participants.findJoinedUserIds(recruitment.getId(), RecruitmentParticipantStatus.JOINED).stream()
                .filter(userId -> !userId.equals(authorId))
                .toList();
    }

    // 호출한 모집 트랜잭션에서 알림함과 개별 기기 발송 작업을 함께 저장
    private void publish(Recruitments recruitment, String type, String eventId, String title,
                         List<Long> recipients, OffsetDateTime pushExpiresAt) {
        String targetId = recruitment.getPublicId().toString();
        // 기존 알림과 같은 중복 방지 키를 유지한다.
        String sourceId = recruitment.getId().toString();
        if (eventId != null) {
            sourceId += ":" + eventId;
        }
        String body = recruitment.getHiddenReason() == RecruitmentHiddenReason.ADMIN_ACTION
                ? Recruitments.HIDDEN_TITLE : recruitment.getTitle();
        var event = new NotificationEvent(NotificationCategory.RECRUITMENT, type, sourceId, title,
                body, "RECRUITMENT", targetId, pushExpiresAt);
        notifications.publish(event, recipients);
    }
}
