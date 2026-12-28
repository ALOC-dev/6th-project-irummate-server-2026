package com.irummate.domain.auth.scheduler;

import com.irummate.domain.auth.repository.AppleCredentialRepository;
import com.irummate.domain.auth.service.AppleCredentialService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class AppleRevocationScheduler {
    private final AppleCredentialRepository appleCredentialRepository;
    private final AppleCredentialService appleCredentialService;

    @Scheduled(fixedDelayString = "${apple.revocation.retry-interval-ms:3600000}")
    public void retryPendingRevocations() {
        for (Long userId : appleCredentialRepository.findPendingIds(PageRequest.of(0, 20))) {
            try { appleCredentialService.revokePending(userId); }
            catch (Exception e) { log.warn("Failed to retry Apple token revocation. userId={}, type={}", userId, e.getClass().getSimpleName()); }
        }
    }
}
