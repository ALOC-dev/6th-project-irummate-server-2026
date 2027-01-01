package com.irummate.domain.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class AuthStatusResponseDto {

    private final boolean authenticated;
    private final UserInfo user;

    @Getter
    @Builder
    @Schema(name = "AuthStatusUserInfo")
    public static class UserInfo {
        private final String id;
        @Schema(nullable = true, types = {"string", "null"})
        private final String nickname;
        private final String onboardingStage;
        private final String role;
        private final String status;
        private final String certificationStatus;
        private final Boolean detailsCompleted;
        private final Boolean surveyCompleted;
    }
}
