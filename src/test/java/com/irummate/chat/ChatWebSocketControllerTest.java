package com.irummate.chat;

import com.irummate.domain.chat.dto.ChatEventType;
import com.irummate.domain.chat.entity.ChatMessage;
import com.irummate.domain.user.entity.Users;
import tools.jackson.databind.json.JsonMapper;
import com.irummate.domain.chat.dto.ChatMessageEventDto;
import com.irummate.domain.chat.dto.ChatMessageSendRequestDto;
import com.irummate.domain.chat.controller.ChatWebSocketController;
import com.irummate.domain.chat.service.ChatDelivery;
import com.irummate.domain.chat.service.ChatService;
import com.irummate.global.jwt.WebSocketPrincipal;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.simp.annotation.SendToUser;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChatWebSocketControllerTest {

    @Test
    void nullSenderNameDoesNotImplyWithdrawal() {
        Users sender = Users.builder().oauthId("sender").build();
        ChatMessage message = ChatMessage.create(null, sender, "hello");
        JsonMapper mapper = new JsonMapper();
        var active = mapper.valueToTree(ChatMessageEventDto.from(7L, message, "sender", false));
        assertThat(active.get("senderName").isNull()).isTrue();
        assertThat(active.get("senderWithdrawn").booleanValue()).isFalse();

        sender.withdraw();
        var withdrawn = mapper.valueToTree(ChatMessageEventDto.from(7L, message, "sender", false));
        assertThat(withdrawn.get("senderName").isNull()).isTrue();
        assertThat(withdrawn.get("senderWithdrawn").booleanValue()).isTrue();
    }

    @Test
    void forwardsSavedMessageToChatDelivery() {
        ChatService chatService = mock(ChatService.class);
        ChatDelivery delivery = mock(ChatDelivery.class);
        ChatWebSocketController controller = new ChatWebSocketController(chatService, delivery);
        ChatMessageSendRequestDto request = mock(ChatMessageSendRequestDto.class);
        LocalDateTime createdAt = LocalDateTime.of(2026, 9, 24, 20, 0);
        ChatMessageEventDto response = new ChatMessageEventDto(
                ChatEventType.MESSAGE,
                7L,
                106L,
                "hashed-sender",
                "hello",
                createdAt,
                false,
                "Sender",
                false,
                null
        );
        when(request.getRoomId()).thenReturn(7L);
        when(request.getMessage()).thenReturn("hello");
        when(chatService.sendMessage(7L, 1L, "hello")).thenReturn(response);

        assertThat(controller.sendMessage(request, new WebSocketPrincipal(1L), "socket-1")).isNull();

        verify(delivery).publishMessage(1L, response);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "00000000-0000-0000-0000-000000000106")
    void convertsSendBusinessExceptionToSessionErrorPayload(String clientId) throws Exception {
        ChatService chatService = mock(ChatService.class);
        ChatDelivery delivery = mock(ChatDelivery.class);
        ChatWebSocketController controller = new ChatWebSocketController(chatService, delivery);
        ChatMessageSendRequestDto request = mock(ChatMessageSendRequestDto.class);
        UUID clientMessageId = clientId == null ? null : UUID.fromString(clientId);

        when(request.getRoomId()).thenReturn(7L);
        when(request.getMessage()).thenReturn("hello");
        when(request.getClientMessageId()).thenReturn(clientMessageId);
        var exception = new BusinessException(ErrorCode.CHAT_ROOM_CLOSED);
        if (clientMessageId == null) {
            when(chatService.sendMessage(7L, 1L, "hello")).thenThrow(exception);
        } else {
            when(chatService.sendMessage(7L, 1L, "hello", clientMessageId)).thenThrow(exception);
        }
        var response = new JsonMapper().valueToTree(
                controller.sendMessage(request, new WebSocketPrincipal(1L), "socket-1"));

        assertThat(response.path("errorCode").asString()).isEqualTo("CHAT_ROOM_CLOSED");
        assertThat(response.path("message").asString()).isEqualTo(ErrorCode.CHAT_ROOM_CLOSED.getMessage());
        assertThat(response.path("roomId").asLong()).isEqualTo(7L);
        if (clientId == null) {
            assertThat(response.has("clientMessageId")).isFalse();
        } else {
            assertThat(response.path("clientMessageId").asString()).isEqualTo(clientId);
        }
        verifyNoInteractions(delivery);

        SendToUser sendToUser = ChatWebSocketController.class
                .getMethod("sendMessage", ChatMessageSendRequestDto.class, Principal.class, String.class)
                .getAnnotation(SendToUser.class);
        assertThat(sendToUser.destinations()).containsExactly("/queue/chat-errors");
        assertThat(sendToUser.broadcast()).isFalse();
    }
}
