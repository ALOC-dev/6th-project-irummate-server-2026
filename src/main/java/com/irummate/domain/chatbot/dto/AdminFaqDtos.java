package com.irummate.domain.chatbot.dto;

import com.irummate.domain.chatbot.entity.FaqCategory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class AdminFaqDtos {
    private AdminFaqDtos() {
    }

    public record Item(long id, String sourceKey, FaqCategory category, String question,
                       String answer, boolean active) {
    }

    public record ListResponse(List<Item> faqs) {
    }

    public record AddRequest(@NotNull @Size(min = 1, max = 50) List<@NotNull @Valid NewFaq> faqs) {
    }

    public record NewFaq(
            @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9._-]{0,99}") String sourceKey,
            @NotNull FaqCategory category,
            @NotBlank @Size(max = 500) String question,
            @NotBlank @Size(max = 8000) String answer) {
    }

    public record AddResponse(int added, int skipped) {
    }

    public record ActiveRequest(@NotNull Boolean active) {
    }
}
