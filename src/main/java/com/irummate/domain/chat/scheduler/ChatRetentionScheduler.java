package com.irummate.domain.chat.scheduler;

import com.irummate.domain.chat.service.ChatRetentionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "chat.retention.enabled", havingValue = "true")
public class ChatRetentionScheduler {
    private static final int MAX_BATCHES = 20;

    private final ChatRetentionService retention;
    private final Clock clock;

    @Scheduled(cron = "45 35 3 * * *", zone = "Asia/Seoul")
    public void purgeExpiredChat() {
        LocalDateTime now = LocalDateTime.now(clock);
        int initialized = 0;
        int messages = 0;
        int rooms = 0;
        int batches = 0;

        for (; batches < MAX_BATCHES; batches++) {
            var result = retention.purgeBatch(now);
            if (!result.processedAnything()) {
                break;
            }
            initialized += result.initializedRooms();
            messages += result.deletedMessages();
            rooms += result.deletedRooms();
        }

        log.info("채팅 파기 작업 완료. batches={}, initializedRooms={}, deletedMessages={}, deletedRooms={}",
                batches, initialized, messages, rooms);
        if (batches == MAX_BATCHES) {
            log.warn("채팅 파기 작업이 일일 배치 상한에 도달했습니다.");
        }
    }
}
