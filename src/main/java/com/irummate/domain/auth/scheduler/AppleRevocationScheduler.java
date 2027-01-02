package com.irummate.domain.auth.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.auth.repository.AppleCredentialRepository;
import com.irummate.domain.auth.service.AppleCredentialService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class AppleRevocationScheduler {
    private final AppleCredentialRepository appleCredentialRepository;
    private final AppleCredentialService appleCredentialService;

    @Scheduled(fixedDelayString = "${apple.revocation.retry-interval-ms:3600000}")
    public void retryPendingRevocations() {
        int completed = 0;
        for (Long userId : appleCredentialRepository.findPendingIds(PageRequest.of(0, 20))) {
            try {
                appleCredentialService.revokePending(userId);
                completed++;
            } catch (Exception e) {
                log.warn("Apple revocation failed: {}", e.getClass().getSimpleName());
                Operations.failure("APPLE_REVOKE", e);
            }
        }
        Operations.batch("APPLE_REVOKE", completed);
    }
}
