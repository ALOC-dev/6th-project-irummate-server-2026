package com.irummate.domain.chatbot.service;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.Getter;

@Getter
public class FaqLimitException extends BusinessException {
    private final long retryAfterSeconds;

    public FaqLimitException(ErrorCode errorCode, long retryAfterSeconds) {
        super(errorCode);
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
