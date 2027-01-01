package com.irummate.domain.chat.entity;

import com.irummate.domain.user.entity.Users;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

@Entity
@Table(
        name = "chat_messages",
        indexes = {
                @Index(name = "idx_chat_messages_room_id_id", columnList = "room_id, id"),
                @Index(name = "idx_chat_messages_retention", columnList = "room_id, created_at, id")
        },
        uniqueConstraints = @UniqueConstraint(name = "uk_chat_message_client_id",
                columnNames = {"room_id", "sender_id", "client_message_id"})
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChatMessage {

    public static final String WITHDRAWN_MESSAGE = "탈퇴한 사용자의 메시지입니다.";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "room_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_chat_messages_room")
    )
    private ChatRoom room;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "sender_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_chat_messages_sender")
    )
    private Users sender;

    @Column(name = "message", nullable = false, length = 500)
    private String message;

    @Column(name = "client_message_id", updatable = false)
    private UUID clientMessageId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private ChatMessage(ChatRoom room, Users sender, String message, UUID clientMessageId) {
        this.room = room;
        this.sender = sender;
        this.message = message;
        this.clientMessageId = clientMessageId;
    }

    public static ChatMessage create(ChatRoom room, Users sender, String message) {
        return create(room, sender, message, null);
    }

    public static ChatMessage create(ChatRoom room, Users sender, String message, UUID clientMessageId) {
        return new ChatMessage(room, sender, message, clientMessageId);
    }

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }
}
