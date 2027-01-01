package com.irummate.domain.auth.scheduler;

import com.irummate.domain.auth.repository.PendingSignupRepository;
import com.irummate.domain.auth.service.SignupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Slf4j
@Component
@RequiredArgsConstructor
public class PendingSignupCleanupScheduler {
    private final PendingSignupRepository pending;
    private final SignupService signups;
    private final Clock clock;

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void cleanup() {
        for (Long id : pending.findExpiredIds(clock.instant(), PageRequest.of(0, 100))) {
            try {
                signups.purgeExpired(id);
            } catch (RuntimeException e) {
                log.warn("임시 가입 정리 실패. id={}, type={}", id, e.getClass().getSimpleName());
            }
        }
    }
}
