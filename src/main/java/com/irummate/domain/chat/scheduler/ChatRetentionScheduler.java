package com.irummate.domain.chat.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.chat.service.ChatRetentionService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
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

        if (batches > 0) {
            Operations.summary("chat_purge", java.util.Map.of("batches", batches,
                    "initialized", initialized, "deletedMessages", messages, "deletedRooms", rooms));
        }
        if (batches == MAX_BATCHES) {
            Operations.limit("CHAT_PURGE", batches);
        }
    }
}
