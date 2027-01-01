package com.irummate.domain.privacy.scheduler;

import com.irummate.domain.privacy.service.PrivacyRecordRetentionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

@Slf4j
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
                log.info("보유 기한 경과 기록 정리 완료. count={}", total);
                return;
            }
        }
        log.warn("보유 기한 경과 기록 정리 배치 상한 도달. count={}", total);
    }

    @Scheduled(cron = "35 * * * * *", zone = "Asia/Seoul")
    public void purgeExpiredAppleFailures() {
        int count = retention.purgeExpiredAppleFailures(clock.instant());
        if (count > 0) {
            log.info("Apple 연결 해제 실패 보유 기한 경과 기록 파기. count={}", count);
        }
    }
}
