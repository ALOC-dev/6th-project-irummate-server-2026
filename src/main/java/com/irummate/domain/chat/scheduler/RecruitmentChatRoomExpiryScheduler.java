package com.irummate.domain.chat.scheduler;

import com.irummate.domain.chat.service.RecruitmentChatRoomExpiryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class RecruitmentChatRoomExpiryScheduler {

    private final RecruitmentChatRoomExpiryService expiryService;

    // 게시글 마감·종료 작업과 시작 시각을 엇갈리게 둔다.
    @Scheduled(cron = "15 * * * * *", zone = "Asia/Seoul")
    public void closeExpiredRooms() {
        try {
            int updatedCount = expiryService.closeExpiredRooms();
            log.debug("모집 채팅방 일괄 종료 완료: count={}", updatedCount);
        } catch (PessimisticLockingFailureException e) {
            log.warn("모집 채팅방 일괄 종료 잠금 충돌: exception={}", e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            log.error("모집 채팅방 일괄 종료 실패", e);
        }
    }
}
