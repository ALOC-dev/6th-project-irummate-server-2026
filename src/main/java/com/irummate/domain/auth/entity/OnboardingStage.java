package com.irummate.domain.auth.entity;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;

// 기숙사 인증 및 선택 동의는 가입 완료 조건에서 제외한다.
public enum OnboardingStage {
    AGE_CONFIRMATION(ErrorCode.AGE_CONFIRMATION_REQUIRED),
    PROFILE_CONSENT(ErrorCode.PROFILE_CONSENT_REQUIRED),
    TERMS_CONSENT(ErrorCode.TERMS_CONSENT_REQUIRED),
    DETAILS(ErrorCode.USER_DETAILS_REQUIRED),
    NICKNAME(ErrorCode.NICKNAME_REQUIRED),
    COMPLETE(null);

    private final ErrorCode requiredAction;

    OnboardingStage(ErrorCode requiredAction) {
        this.requiredAction = requiredAction;
    }

    public void requireCompletion(boolean allowMissingNickname) {
        if (this == COMPLETE || (allowMissingNickname && this == NICKNAME)) return;
        throw new BusinessException(requiredAction);
    }
}
