package com.irummate.domain.chat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.UUID;

public record ChatMessageSendErrorDto(
        String errorCode,
        String message,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long roomId,
        @JsonInclude(JsonInclude.Include.NON_NULL) UUID clientMessageId
) {
}
