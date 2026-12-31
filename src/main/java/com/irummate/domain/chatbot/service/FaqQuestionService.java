package com.irummate.domain.chatbot.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Semaphore;

@Service
public class FaqQuestionService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.irummate.domain.privacy.service.PrivacyConsentService consentService;

    private static final long SECONDS_PER_MINUTE = 60;
    private final FaqChatService chat;
    private final DormitoryFaqRepository repository;
    private final FaqDailyQuota dailyQuota;
    private final Clock clock;
    private final Semaphore permits;
    private final int minuteLimit;
    private final Duration timeout;
    private final Cache<Long, MinuteUsage> minuteUsage = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(2)).build();

    public FaqQuestionService(FaqChatService chat, DormitoryFaqRepository repository,
                              FaqDailyQuota dailyQuota, Clock clock,
                              @Value("${faq.ask.max-concurrent:4}") int maxConcurrent,
                              @Value("${faq.ask.user-minute-limit:5}") int minuteLimit,
                              @Value("${faq.ask.timeout:15s}") Duration timeout) {
        if (maxConcurrent < 1 || minuteLimit < 1 || timeout.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("FAQ concurrency, rate and timeout must be positive");
        }
        this.chat = chat;
        this.repository = repository;
        this.dailyQuota = dailyQuota;
        this.clock = clock;
        this.permits = new Semaphore(maxConcurrent);
        this.minuteLimit = minuteLimit;
        this.timeout = timeout;
    }

    public String ask(long userId, String question) {
        if (!permits.tryAcquire()) {
            throw new FaqLimitException(ErrorCode.FAQ_BUSY, 2);
        }
        try {
            var budget = new FaqRequestBudget(timeout);
            budget.beforeTransfer(() -> consentService.requireFaqTransferConsent(userId));
            if (!repository.existsByIsActiveTrueAndEmbeddingIsNotNull()) {
                throw new BusinessException(ErrorCode.FAQ_UNAVAILABLE);
            }
            reserveMinute(userId);
            budget.check();
            dailyQuota.reserve(userId);
            try {
                String answer = chat.chat(question, budget);
                budget.check();
                return answer;
            } catch (IllegalStateException exception) {
                // Provider or model-response failure. Do not expose provider details to the caller.
                throw new BusinessException(ErrorCode.FAQ_UNAVAILABLE);
            }
        } finally {
            permits.release();
        }
    }

    private void reserveMinute(long userId) {
        long now = clock.instant().getEpochSecond();
        long minute = now / SECONDS_PER_MINUTE;
        minuteUsage.asMap().compute(userId, (key, usage) -> {
            int count = usage == null || usage.minute() != minute ? 0 : usage.count();
            if (count >= minuteLimit) {
                throw new FaqLimitException(ErrorCode.FAQ_RATE_LIMIT_EXCEEDED,
                        SECONDS_PER_MINUTE - now % SECONDS_PER_MINUTE);
            }
            return new MinuteUsage(minute, count + 1);
        });
    }

    private record MinuteUsage(long minute, int count) {}
}
