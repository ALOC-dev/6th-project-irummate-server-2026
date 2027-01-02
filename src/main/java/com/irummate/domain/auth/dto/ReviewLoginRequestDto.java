package com.irummate.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ReviewLoginRequestDto(
        @NotBlank @Size(max = 80) String email,
        @NotBlank @Size(max = 72) String password
) {
    @Override
    public String toString() {
        return "ReviewLoginRequestDto[credentials redacted]";
    }
}
