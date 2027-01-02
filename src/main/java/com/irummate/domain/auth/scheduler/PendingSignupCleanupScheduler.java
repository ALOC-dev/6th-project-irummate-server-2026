package com.irummate.domain.auth.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.auth.repository.PendingSignupRepository;
import com.irummate.domain.auth.service.SignupService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@RequiredArgsConstructor
public class PendingSignupCleanupScheduler {
    private final PendingSignupRepository pending;
    private final SignupService signups;
    private final Clock clock;

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void cleanup() {
        int completed = 0;
        for (Long id : pending.findExpiredIds(clock.instant(), PageRequest.of(0, 100))) {
            try {
                signups.purgeExpired(id);
                completed++;
            } catch (Exception e) {
                Operations.failure("PENDING_SIGNUP_PURGE", e);
            }
        }
        Operations.batch("PENDING_SIGNUP_PURGE", completed);
    }
}
