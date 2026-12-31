package com.irummate.domain.chatbot.service;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.openai.client.OpenAIClient;

import java.time.Duration;

final class FaqRequestBudget {
    private final long deadline;
    private Runnable beforeTransfer = () -> {};

    void beforeTransfer(Runnable check) {
        beforeTransfer = check;
    }

    FaqRequestBudget(Duration timeout) {
        this.deadline = System.nanoTime() + timeout.toNanos();
    }

    void check() {
        remaining();
    }

    OpenAIClient clientFor(OpenAIClient client) {
        beforeTransfer.run();
        Duration timeout = remaining();
        return client.withOptions(options -> options.timeout(timeout).maxRetries(0));
    }

    private Duration remaining() {
        long nanos = deadline - System.nanoTime();
        if (nanos < 1_000_000) {
            throw new BusinessException(ErrorCode.FAQ_UNAVAILABLE);
        }
        return Duration.ofNanos(nanos);
    }
}
