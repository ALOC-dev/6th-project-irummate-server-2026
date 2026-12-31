package com.irummate.domain.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AgeConfirmationRequestDto(@NotNull Boolean ageConfirmed,
                                        @NotBlank @Size(max = 20) String ageDocumentVersion) {}
