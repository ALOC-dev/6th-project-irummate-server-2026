package com.irummate.domain.privacy.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.privacy.service.PrivacyRecordRetentionService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
public class PrivacyRecordRetentionScheduler {
    private static final int MAX_BATCHES = 10;

    private final PrivacyRecordRetentionService retention;
    private final Clock clock;

    @Scheduled(cron = "25 50 3 * * *", zone = "Asia/Seoul")
    public void purgeExpiredRecords() {
        LocalDateTime now = LocalDateTime.now(clock);
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int count = retention.purgeBatch(now);
            total += count;
            if (count == 0) {
                Operations.batch("PRIVACY_PURGE", total);
                return;
            }
        }
        Operations.limit("PRIVACY_PURGE", total);
    }

    @Scheduled(cron = "35 * * * * *", zone = "Asia/Seoul")
    public void purgeExpiredAppleFailures() {
        int count = retention.purgeExpiredAppleFailures(clock.instant());
        if (count > 0) {
            Operations.batch("APPLE_RECORD_PURGE", count);
        }
    }
}
