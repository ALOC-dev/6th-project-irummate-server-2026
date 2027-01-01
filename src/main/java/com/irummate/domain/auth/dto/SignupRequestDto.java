package com.irummate.domain.auth.dto;

import com.irummate.domain.privacy.dto.ConsentRequests.Agreement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SignupRequestDto(
        @NotBlank @Size(max = 128) String signupToken,
        @NotNull Boolean ageConfirmed,
        @NotBlank @Size(max = 20) String ageDocumentVersion,
        @Valid @NotNull Agreement termsOfService,
        @Valid @NotNull Agreement profileCollection) {

    public record Cancel(@NotBlank @Size(max = 128) String signupToken) {}
}
