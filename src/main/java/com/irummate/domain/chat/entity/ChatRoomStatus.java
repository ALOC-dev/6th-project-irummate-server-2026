package com.irummate.domain.chat.entity;

import java.time.LocalDateTime;

public enum ChatRoomStatus {
    OPEN,
    CLOSED;

    public ChatRoomStatus effectiveAt(LocalDateTime closeAt, LocalDateTime now) {
        return closeAt != null && !closeAt.isAfter(now) ? CLOSED : this;
    }
}
