package com.irummate.domain.chat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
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
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String senderName;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String senderProfileImageUrl;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final Integer unreadCount;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final Integer totalUnreadCount;

    public static ChatMessageEventDto from(Long roomId, ChatMessageResponseDto message) {
        return from(roomId, message, null);
    }

    public static ChatMessageEventDto from(Long roomId, ChatMessageResponseDto message, ChatNotificationDto notification) {
        return new ChatMessageEventDto(
                ChatEventType.MESSAGE,
                roomId,
                message.getMessageId(),
                message.getSenderId(),
                message.getMessage(),
                message.getCreatedAt(),
                message.getIsRead(),
                notification == null ? null : notification.getSenderName(),
                notification == null ? null : notification.getSenderProfileImageUrl(),
                notification == null ? null : notification.getUnreadCount(),
                notification == null ? null : notification.getTotalUnreadCount()
        );
    }
}
