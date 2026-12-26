package com.irummate.domain.chat.dto;

import java.util.UUID;

public record ChatSendAckDto(ChatEventType type, Long roomId, UUID clientMessageId, Long messageId) {

    public ChatSendAckDto(Long roomId, UUID clientMessageId, Long messageId) {
        this(ChatEventType.SEND_ACK, roomId, clientMessageId, messageId);
    }
}
