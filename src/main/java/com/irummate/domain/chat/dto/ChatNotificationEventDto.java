package com.irummate.domain.chat.dto;

public record ChatNotificationEventDto(ChatEventType type, Long roomId, Long messageId,
                                       int unreadCount, int totalUnreadCount) {

    public ChatNotificationEventDto(Long roomId, Long messageId, int unreadCount, int totalUnreadCount) {
        this(ChatEventType.NOTIFICATION, roomId, messageId, unreadCount, totalUnreadCount);
    }
}
