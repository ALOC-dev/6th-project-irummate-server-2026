package com.irummate.chat;

import com.irummate.domain.chat.dto.ChatEventType;
import com.irummate.domain.chat.dto.ChatReadEventDto;
import com.irummate.domain.chat.dto.ChatReadRequestDto;
import com.irummate.domain.chat.dto.ChatReadResponseDto;
import com.irummate.domain.chat.dto.ChatReadResult;
import com.irummate.domain.chat.controller.ChatController;
import com.irummate.domain.chat.service.ChatDelivery;
import com.irummate.domain.chat.service.ChatService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.MessageDeliveryException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatControllerTest {

    private final ChatService chatService = mock(ChatService.class);
    private final ChatDelivery delivery = mock(ChatDelivery.class);
    private final ChatController controller = new ChatController(chatService, delivery);

    @Test
    void publishesReadEventWhenMessagesWereUpdated() {
        ChatReadEventDto event = new ChatReadEventDto(ChatEventType.READ, 7L, "reader", 105L);
        when(chatService.markMessagesAsRead(7L, 2L, 105L))
                .thenReturn(new ChatReadResult(new ChatReadResponseDto(true), event));

        controller.markMessagesAsRead(7L, 2L, new ChatReadRequestDto(105L));

        verify(delivery).publishRead(7L, event);
    }

    @Test
    void doesNotPublishReadEventWhenNothingWasUpdated() {
        when(chatService.markMessagesAsRead(7L, 2L, 105L))
                .thenReturn(new ChatReadResult(new ChatReadResponseDto(true), null));

        controller.markMessagesAsRead(7L, 2L, new ChatReadRequestDto(105L));

        verifyNoInteractions(delivery);
    }

    @Test
    void returnsSuccessIfDeliveryFailsAfterTheCursorWasSaved() {
        var event = ChatReadEventDto.of(7L, "reader", 105L);
        when(chatService.markMessagesAsRead(7L, 2L, 105L))
                .thenReturn(new ChatReadResult(new ChatReadResponseDto(true), event));
        doThrow(new MessageDeliveryException("test publication failure")).when(delivery).publishRead(7L, event);

        assertThat(controller.markMessagesAsRead(7L, 2L, new ChatReadRequestDto(105L)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }
}
