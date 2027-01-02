package com.irummate.domain.chat.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.chat.service.RecruitmentChatRoomExpiryService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RecruitmentChatRoomExpiryScheduler {

    private final RecruitmentChatRoomExpiryService expiryService;

    // 게시글 마감·종료 작업과 시작 시각을 엇갈리게 둔다.
    @Scheduled(cron = "15 * * * * *", zone = "Asia/Seoul")
    public void closeExpiredRooms() {
        try {
            int updatedCount = expiryService.closeExpiredRooms();
            Operations.batch("RECRUITMENT_CHAT_END", updatedCount);
        } catch (RuntimeException e) {
            Operations.failure("RECRUITMENT_CHAT_END", e);
        }
    }
}
