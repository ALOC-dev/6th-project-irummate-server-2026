package com.irummate.domain.chat.dto;

import java.util.UUID;

public record ChatSendAckDto(Long roomId, UUID clientMessageId, Long messageId) {}
