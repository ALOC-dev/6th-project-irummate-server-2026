package com.irummate.domain.chat.dto;

import com.irummate.domain.chat.entity.ChatMessage;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.LocalDateTime;

@Getter
@AllArgsConstructor
public class ChatMessageEventDto {

    private final ChatEventType type;
    private final Long roomId;
    private final Long messageId;
    private final String senderId;
    private final String message;
    private final LocalDateTime createdAt;
    private final Boolean isRead;
    private final String senderName;
    private final boolean senderWithdrawn;
    private final String senderProfileImageUrl;

    public static ChatMessageEventDto from(Long roomId, ChatMessage message, String senderId, Boolean isRead) {
        return new ChatMessageEventDto(
                ChatEventType.MESSAGE,
                roomId,
                message.getId(),
                senderId,
                message.getMessage(),
                message.getCreatedAt(),
                isRead,
                message.getSender().getNickname(),
                message.getSender().isWithdrawn(),
                message.getSender().getProfileImageUrl()
        );
    }
}
