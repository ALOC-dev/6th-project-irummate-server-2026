package com.irummate.domain.chat.controller;

import com.irummate.global.logging.Operations;
import com.irummate.domain.chat.dto.ChatMessageEventDto;
import com.irummate.domain.chat.dto.ChatMessageSendErrorDto;
import com.irummate.domain.chat.dto.ChatMessageSendRequestDto;
import com.irummate.domain.chat.dto.ChatSendAckDto;
import com.irummate.domain.chat.service.ChatDelivery;
import com.irummate.domain.chat.service.ChatService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.WebSocketPrincipal;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Controller;

import java.security.Principal;

@Controller
public class ChatWebSocketController {

    private final ChatService chatService;
    private final ChatDelivery chatDelivery;

    public ChatWebSocketController(ChatService chatService, ChatDelivery chatDelivery) {
        this.chatService = chatService;
        this.chatDelivery = chatDelivery;
    }

    @MessageMapping("/chat/send")
    @SendToUser(destinations = "/queue/chat-errors", broadcast = false)
    public ChatMessageSendErrorDto sendMessage(
            @Payload ChatMessageSendRequestDto requestDto,
            Principal principal,
            @Header(name = SimpMessageHeaderAccessor.SESSION_ID_HEADER) String socketId
    ) {
        try {
            deliverMessage(requestDto, principal, socketId);
            Operations.sent();
            return null;
        } catch (BusinessException exception) {
            Operations.failure("CHAT_SEND", exception);
            return new ChatMessageSendErrorDto(
                    exception.getErrorCode().name(),
                    exception.getMessage(),
                    requestDto == null ? null : requestDto.getRoomId(),
                    requestDto == null ? null : requestDto.getClientMessageId()
            );
        }
    }

    private void deliverMessage(ChatMessageSendRequestDto requestDto, Principal principal, String socketId) {
        if (requestDto == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        Long senderId = resolveSenderId(principal);
        Long roomId = requestDto.getRoomId();

        var clientMessageId = requestDto.getClientMessageId();
        if (clientMessageId == null) {
            publish(senderId, save(() -> chatService.sendMessage(roomId, senderId, requestDto.getMessage())));
            return;
        }

        var result = save(() -> chatService.sendMessage(roomId, senderId, requestDto.getMessage(), clientMessageId));
        try {
            chatDelivery.acknowledge(socketId, new ChatSendAckDto(roomId, clientMessageId, result.event().getMessageId()));
        } catch (MessagingException exception) {
            Operations.failure("CHAT_ACK", exception);
        }
        if (result.created()) {
            publish(senderId, result.event());
        }
    }

    private <T> T save(java.util.function.Supplier<T> write) {
        try {
            return write.get();
        } catch (BusinessException rejected) {
            throw rejected;
        } catch (RuntimeException failure) {
            Operations.failure("CHAT_SAVE", failure);
            throw failure;
        }
    }

    private void publish(Long senderId, ChatMessageEventDto event) {
        try {
            chatDelivery.publishMessage(senderId, event);
        } catch (RuntimeException failure) {
            Operations.failure("CHAT_DELIVERY", failure);
            throw failure;
        }
    }

    private Long resolveSenderId(Principal principal) {
        if (principal instanceof WebSocketPrincipal webSocketPrincipal) {
            return webSocketPrincipal.getUserId();
        }

        throw new BusinessException(ErrorCode.WEBSOCKET_UNAUTHORIZED);
    }
}
