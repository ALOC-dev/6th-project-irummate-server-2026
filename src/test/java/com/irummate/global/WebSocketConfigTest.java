package com.irummate.global;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.chat.service.ChatSocketSessions;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.global.security.AccessTokenAuthenticationService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.config.OriginProperties;
import com.irummate.global.config.WebSocketConfig;
import com.irummate.global.jwt.WebSocketPrincipal;
import com.irummate.global.websocket.WebSocketStompErrorHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.StompWebSocketEndpointRegistration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebSocketConfigTest {

    private final AccessTokenAuthenticationService authenticationService = mock(AccessTokenAuthenticationService.class);
    private final WebSocketConfig config = new WebSocketConfig(
            authenticationService,
            mock(WebSocketStompErrorHandler.class),
            mock(ChatSocketSessions.class),
            new OriginProperties(List.of("https://test.irummate.com"))
    );
    private final MessageChannel channel = mock(MessageChannel.class);

    @Test
    void usesConfiguredOriginsForSockJs() {
        var registry = mock(StompEndpointRegistry.class);
        var endpoint = mock(StompWebSocketEndpointRegistration.class);
        when(registry.addEndpoint("/ws/chat")).thenReturn(endpoint);
        when(endpoint.setAllowedOrigins("https://test.irummate.com")).thenReturn(endpoint);

        config.registerStompEndpoints(registry);

        verify(endpoint).setAllowedOrigins("https://test.irummate.com");
        verify(endpoint).withSockJS();
    }

    @Test
    void allowsOnlyExactChatSendDestination() {
        givenActiveUser(2L);
        Message<byte[]> message = stompMessage(StompCommand.SEND, "/app/chat/send", principal(2L));
        assertThat(inboundInterceptor().preSend(message, channel)).isSameAs(message);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "/topic/room/7", "/queue/user/other", "/user/queue/chat-errors",
            "/app/unknown", "/app/chat/send/extra", "/app/chat/sender", "/app/chat/send?x=1"})
    void rejectsEveryOtherSendDestination(String destination) {
        givenActiveUser(2L);
        Message<byte[]> message = stompMessage(StompCommand.SEND, destination, principal(2L));
        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_WEBSOCKET_DESTINATION));
    }

    @Test
    void rejectsUnauthenticatedSend() {
        Message<byte[]> message = stompMessage(StompCommand.SEND, "/app/chat/send", null);
        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.WEBSOCKET_UNAUTHORIZED));
    }

    @Test
    void rejectsServerMessageCommandFromClientEvenWithAllowedDestination() {
        givenActiveUser(2L);
        Message<byte[]> message = stompMessage(StompCommand.MESSAGE, "/app/chat/send", principal(2L));
        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_WEBSOCKET_DESTINATION));
    }

    @Test
    void alternativeStompHandshakeAuthenticatesSameAsConnect() {
        when(authenticationService.authenticate("token")).thenReturn(
                new AccessTokenAuthenticationService.AuthenticatedAccessToken(2L, UserRole.USER, SESSION_ID, EXPIRY, OnboardingStage.COMPLETE));
        var accessor = StompHeaderAccessor.create(StompCommand.STOMP);
        accessor.setNativeHeader("Authorization", "Bearer token");
        accessor.setLeaveMutable(true);
        var message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        inboundInterceptor().preSend(message, channel);

        assertThat(accessor.getUser()).isInstanceOfSatisfying(WebSocketPrincipal.class, user -> {
            assertThat(user.getUserId()).isEqualTo(2L);
            assertThat(user.getSessionId()).isEqualTo(SESSION_ID);
        });
    }

    @Test
    void rejectsConnectWithoutValidAuthentication() {
        Message<byte[]> message = stompMessage(StompCommand.CONNECT, null, null);

        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        org.assertj.core.api.Assertions.assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.WEBSOCKET_UNAUTHORIZED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/room/7", "/queue/user/legacy"})
    void rejectsLegacyChatSubscriptions(String destination) {
        givenActiveUser(2L);
        Message<byte[]> message = stompMessage(
                StompCommand.SUBSCRIBE,
                destination,
                principal(2L)
        );

        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        org.assertj.core.api.Assertions.assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.INVALID_WEBSOCKET_DESTINATION));
    }

    @Test
    void rejectsConnectForAnAdminAccount() {
        when(authenticationService.authenticate("token")).thenReturn(
                new AccessTokenAuthenticationService.AuthenticatedAccessToken(2L, UserRole.ADMIN, SESSION_ID, EXPIRY, OnboardingStage.COMPLETE));
        var accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer token");
        accessor.setLeaveMutable(true);
        var message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.WEBSOCKET_UNAUTHORIZED));
    }

    @Test
    void rejectsInvalidSubscriptionDestination() {
        givenActiveUser(2L);
        Message<byte[]> message = stompMessage(
                StompCommand.SUBSCRIBE,
                "/topic/unknown/7",
                principal(2L)
        );

        assertThatThrownBy(() -> inboundInterceptor().preSend(message, channel))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        org.assertj.core.api.Assertions.assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.INVALID_WEBSOCKET_DESTINATION));
    }

    @Test
    void allowsOnlyExactChatErrorUserDestination() {
        givenActiveUser(2L);
        Message<byte[]> allowed = stompMessage(
                StompCommand.SUBSCRIBE,
                "/user/queue/chat-errors",
                principal(2L)
        );

        assertThat(inboundInterceptor().preSend(allowed, channel)).isSameAs(allowed);

        Message<byte[]> arbitraryUserDestination = stompMessage(
                StompCommand.SUBSCRIBE,
                "/user/queue/other-errors",
                principal(2L)
        );

        assertThatThrownBy(() -> inboundInterceptor().preSend(arbitraryUserDestination, channel))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        assertThat(exception.getErrorCode())
                                .isEqualTo(ErrorCode.INVALID_WEBSOCKET_DESTINATION));
    }

    private void givenActiveUser(Long userId) {
        when(authenticationService.validateSession(userId, SESSION_ID, EXPIRY))
                .thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(
                        userId, UserRole.USER, SESSION_ID, EXPIRY, OnboardingStage.COMPLETE));
    }

    private static final UUID SESSION_ID = UUID.randomUUID();
    private static final Instant EXPIRY = Instant.now().plusSeconds(900);

    private WebSocketPrincipal principal(Long userId) {
        return new WebSocketPrincipal(userId, SESSION_ID, EXPIRY);
    }

    private Message<byte[]> stompMessage(StompCommand command, String destination, WebSocketPrincipal principal) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setDestination(destination);
        accessor.setUser(principal);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private org.springframework.messaging.support.ChannelInterceptor inboundInterceptor() {
        return ReflectionTestUtils.invokeMethod(config, "createInboundInterceptor");
    }
}
