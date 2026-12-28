package com.irummate;

import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.chat.dto.ChatMessageResponseDto;
import com.irummate.domain.chat.entity.ChatMessage;
import com.irummate.domain.chat.entity.ChatRoomStatus;
import com.irummate.domain.chat.entity.ChatRoomType;
import com.irummate.domain.chat.controller.ChatWebSocketController;
import com.irummate.domain.chat.dto.ChatMessageSendRequestDto;
import com.irummate.domain.chat.dto.ChatSendAckDto;
import com.irummate.domain.chat.service.ChatDelivery;
import com.irummate.domain.notification.repository.PushJobRepository;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.recruitment.dto.RecruitmentCreateRequestDto;
import com.irummate.domain.recruitment.dto.RecruitmentParticipantRemoveRequestDto;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;
import com.irummate.domain.recruitment.service.RecruitmentNotificationService;
import com.irummate.domain.recruitment.service.RecruitmentParticipationService;
import com.irummate.domain.recruitment.service.RecruitmentService;
import com.irummate.domain.user.service.UserDetailsService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.WebSocketPrincipal;
import com.irummate.global.security.AccessTokenAuthenticationService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.JsonNode;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutionException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@TestPropertySource(properties = "notification.push.enabled=false")
class StompSecurityIntegrationTest extends SecurityIntegrationSupport {
    @Autowired SimpUserRegistry users;
    @Autowired AccessTokenAuthenticationService authentication;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired RecruitmentService recruitmentService;
    @Autowired RecruitmentParticipationService recruitmentParticipation;
    @Autowired PushJobRepository pushJobs;
    @Autowired NotificationService notifications;
    @Autowired TransactionTemplate transactions;
    @Autowired UserBlockService userBlocks;
    @Autowired UserDetailsService userDetails;
    @Autowired ChatDelivery chatDelivery;
    @MockitoBean RecruitmentNotificationService recruitmentNotifications;
    private final List<WebSocketStompClient> clients = new ArrayList<>();
    private final List<Connection> connections = new ArrayList<>();

    @BeforeEach
    void onboardChatMembers() {
        for (long id : new long[]{ALICE, BOB, OUTSIDER}) completeOnboarding(id);
    }

    @Test
    void incompleteMemberCannotConnect() throws Exception {
        jdbc.update("UPDATE users SET nickname=NULL WHERE id=?", ALICE);
        assertThatThrownBy(() -> connect(access(ALICE, aliceSession))).isInstanceOf(ExecutionException.class);
        assertThat(connections.getLast().errors.poll(3, TimeUnit.SECONDS)).contains("WEBSOCKET_UNAUTHORIZED");
    }

    @Test
    void staleConsentStopsDeliveryToAnAlreadySubscribedMember() throws Exception {
        var bob = connect(access(BOB, bobSession));
        var events = subscribe(bob, BOB, "/user/queue/chat-events");
        jdbc.update("UPDATE privacy_consents SET terms_of_service_document_version='0.9' WHERE user_id=?", BOB);
        var event = chatService.sendMessage(roomId, ALICE, "not for stale sessions");
        chatDelivery.publishMessage(ALICE, event);
        assertThat(events.poll(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void withdrawalRedactsStoredHistoryAndPreviewsInBothRoomTypes() throws Exception {
        // There is no external credential for this test user, so withdrawal makes no provider call.
        jdbc.update("UPDATE users SET provider='APPLE' WHERE id=?", ALICE);
        var recruitmentId = recruitmentService.createRecruitment(BOB, RecruitmentCreateRequestDto.builder()
                .category(RecruitmentCategory.MEAL).title("Withdrawal chat").maxParticipants(3)
                .activityAt(LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(1)).build()).getRecruitmentId();
        recruitmentParticipation.joinRecruitment(ALICE, recruitmentId);
        long groupRoom = chatService.getChatRooms(BOB).getRooms().stream()
                .filter(room -> room.getType() == ChatRoomType.RECRUITMENT).findFirst().orElseThrow().getRoomId();
        for (long id : List.of(roomId, groupRoom)) {
            chatService.sendMessage(id, BOB, "keep this message");
        }
        var direct = chatService.sendMessage(roomId, ALICE, "private detail in direct chat");
        var group = chatService.sendMessage(groupRoom, ALICE, "private detail in group chat");
        var previewTimes = chatService.getChatRooms(BOB).getRooms().stream().collect(
                java.util.stream.Collectors.toMap(room -> room.getRoomId(), room -> room.getLastMessageTime()));
        var bob = connect(access(BOB, bobSession));
        var events = subscribe(bob, BOB, "/user/queue/chat-events");

        userDetails.withdraw(ALICE);

        assertThat(jdbc.queryForList("SELECT message FROM chat_messages WHERE sender_id=? ORDER BY id",
                String.class, ALICE)).containsExactly(ChatMessage.WITHDRAWN_MESSAGE, ChatMessage.WITHDRAWN_MESSAGE);
        for (var event : List.of(direct, group)) {
            assertThat(chatService.getMessages(event.getRoomId(), BOB, null, 10).getMessages())
                    .extracting(ChatMessageResponseDto::getMessage)
                    .containsExactlyInAnyOrder("keep this message", ChatMessage.WITHDRAWN_MESSAGE);
            assertThat(chatService.getChatRooms(BOB).getRooms()).anySatisfy(room -> {
                assertThat(room.getRoomId()).isEqualTo(event.getRoomId());
                assertThat(room.getLastMessage()).isEqualTo(ChatMessage.WITHDRAWN_MESSAGE);
                assertThat(room.getLastMessageTime()).isEqualTo(previewTimes.get(event.getRoomId()));
            });
        }
        chatDelivery.publishMessage(ALICE, direct);
        chatDelivery.publishMessage(ALICE, group);
        assertThat(events.poll(250, TimeUnit.MILLISECONDS)).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void withdrawalAndSendFollowTheSameUserLock(boolean sendFirst) throws Exception {
        jdbc.update("UPDATE users SET provider='APPLE' WHERE id=?", ALICE);
        Runnable send = () -> chatService.sendMessage(roomId, ALICE, "racing private message", UUID.randomUUID());
        Runnable withdraw = () -> userDetails.withdraw(ALICE);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var second = transactions.execute(status -> {
                int firstPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                (sendFirst ? send : withdraw).run();
                var secondPid = new CompletableFuture<Integer>();
                var task = executor.submit(() -> transactions.executeWithoutResult(otherStatus -> {
                    secondPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    (sendFirst ? withdraw : send).run();
                }));
                int pid = secondPid.orTimeout(5, TimeUnit.SECONDS).join();
                await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                        "SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, firstPid, pid));
                return task;
            });
            if (sendFirst) {
                second.get(5, TimeUnit.SECONDS);
            } else {
                assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .cause().isInstanceOfSatisfying(BusinessException.class, failure ->
                                assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
            }
        }
        assertThat(jdbc.queryForObject("SELECT status FROM users WHERE id=?", String.class, ALICE))
                .isEqualTo("WITHDRAWN");
        assertThat(jdbc.queryForList("SELECT message FROM chat_messages WHERE sender_id=?", String.class, ALICE))
                .containsExactlyElementsOf(sendFirst ? List.of(ChatMessage.WITHDRAWN_MESSAGE) : List.of());
    }

    @Test
    void chatPushUsesCurrentMembersAndRollsBackWithMessage() {
        registerPushDevice(aliceSession, "sender-device");
        registerPushDevice(bobSession, "offline-member-device");
        registerPushDevice(outsiderSession, "non-member-device");
        chatService.sendMessage(roomId, ALICE, "while push dispatch is disabled");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class)).isZero();

        ReflectionTestUtils.setField(chatService, "chatPushEnabled", true);
        ReflectionTestUtils.setField(notifications, "pushEnabled", true);
        try {
            transactions.executeWithoutResult(transaction -> {
                chatService.sendMessage(roomId, ALICE, "rolled back");
                transaction.setRollbackOnly();
            });
            assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class)).isZero();

            var message = chatService.sendMessage(roomId, ALICE, "private content");
            var lease = UUID.randomUUID();
            var claimed = pushJobs.claim(lease, 10);
            assertThat(claimed).hasSize(1);
            var job = claimed.getFirst();
            var payload = json.readTree(job.payload());
            assertThat(payload.path("body").asString()).isEqualTo("새 메시지가 도착했어요.");
            assertThat(payload.path("data").path("targetId").asString()).isEqualTo(Long.toString(roomId));
            assertThat(jdbc.queryForObject("SELECT event_key FROM push_jobs", String.class))
                    .isEqualTo("CHAT:CHAT_MESSAGE:" + message.getMessageId());
            assertThat(pushJobs.eligibleDevices(List.of(job.id()), lease))
                    .containsEntry(job.id(), new com.irummate.domain.notification.repository.PushJobRepository.EligibleDevice(
                            "offline-member-device", job.payload()));

            jdbc.update("UPDATE chat_room_members SET left_at = now() WHERE room_id = ? AND user_id = ?", roomId, BOB);
            assertThat(pushJobs.eligibleDevices(List.of(job.id()), lease)).isEmpty();
        } finally {
            ReflectionTestUtils.setField(chatService, "chatPushEnabled", false);
            ReflectionTestUtils.setField(notifications, "pushEnabled", false);
        }
    }

    @Test
    void retryAfterPublicationFailureAcknowledgesSavedMessageWithoutAnotherPush() {
        registerPushDevice(bobSession, "retry-device");
        var delivery = mock(ChatDelivery.class);
        var controller = new ChatWebSocketController(chatService, delivery);
        var clientMessageId = UUID.randomUUID();
        var request = json.readValue(json.writeValueAsBytes(java.util.Map.of(
                "roomId", roomId, "message", "retry after delivery failure", "clientMessageId", clientMessageId)),
                ChatMessageSendRequestDto.class);
        var sender = new WebSocketPrincipal(ALICE, aliceSession, Instant.now().plusSeconds(60));
        doThrow(new MessageDeliveryException("test publication failure"))
                .when(delivery).publishMessage(eq(ALICE), any());

        ReflectionTestUtils.setField(chatService, "chatPushEnabled", true);
        ReflectionTestUtils.setField(notifications, "pushEnabled", true);
        try {
            assertThatThrownBy(() -> controller.sendMessage(request, sender, "first-socket"))
                    .isInstanceOf(MessageDeliveryException.class);
            Long messageId = jdbc.queryForObject("SELECT id FROM chat_messages WHERE client_message_id = ?",
                    Long.class, clientMessageId);
            controller.sendMessage(request, sender, "retry-socket");
            verify(delivery).publishMessage(eq(ALICE), any());
            verify(delivery).acknowledge(eq("retry-socket"),
                    eq(new ChatSendAckDto(roomId, clientMessageId, messageId)));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class)).isEqualTo(1);
        } finally {
            ReflectionTestUtils.setField(chatService, "chatPushEnabled", false);
            ReflectionTestUtils.setField(notifications, "pushEnabled", false);
        }
    }

    @Test
    void sharedEventSubscriptionAcknowledgesOnlySendingSocketAndKeepsOneMessageOnRetry() throws Exception {
        var sender = connect(access(ALICE, aliceSession));
        var secondSocket = connect(access(ALICE, aliceSession));
        var recipient = connect(access(BOB, bobSession));
        var senderEvents = subscribe(sender, ALICE, "/user/queue/chat-events");
        var senderErrors = subscribe(sender, ALICE, "/user/queue/chat-errors");
        var secondSocketEvents = subscribe(secondSocket, ALICE, "/user/queue/chat-events");
        var secondSocketErrors = subscribe(secondSocket, ALICE, "/user/queue/chat-errors");
        var recipientEvents = subscribe(recipient, BOB, "/user/queue/chat-events");
        var clientMessageId = UUID.randomUUID();
        byte[] payload = json.writeValueAsBytes(java.util.Map.of(
                "roomId", roomId, "message", "same request", "clientMessageId", clientMessageId));

        sender.session.send(chatHeaders(), payload);
        sender.session.send(chatHeaders(), payload);
        var senderFrames = receiveChatEvents(senderEvents, 3);
        assertThat(senderFrames).extracting(frame -> frame.path("type").asString())
                .containsExactlyInAnyOrder("SEND_ACK", "SEND_ACK", "MESSAGE");
        var firstAcks = senderFrames.stream().filter(frame -> frame.path("type").asString().equals("SEND_ACK")).toList();
        var firstAck = firstAcks.getFirst();
        assertThat(firstAcks.getLast()).isEqualTo(firstAck);
        assertThat(firstAck.path("clientMessageId").asString()).isEqualTo(clientMessageId.toString());
        assertThat(senderFrames).allSatisfy(frame ->
                assertThat(frame.path("messageId").asLong()).isEqualTo(firstAck.path("messageId").asLong()));
        assertThat(receiveChatEvents(secondSocketEvents, 1)).extracting(frame -> frame.path("type").asString())
                .containsExactly("MESSAGE");
        assertThat(receiveChatEvents(recipientEvents, 2)).extracting(frame -> frame.path("type").asString())
                .containsExactlyInAnyOrder("MESSAGE", "NOTIFICATION");
        assertThat(secondSocketEvents.poll(250, TimeUnit.MILLISECONDS)).isNull();
        assertThat(recipientEvents.poll(250, TimeUnit.MILLISECONDS)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isEqualTo(1);

        var nextClientMessageId = UUID.randomUUID();
        sender.session.send(chatHeaders(), json.writeValueAsBytes(java.util.Map.of(
                "roomId", roomId, "message", "same request", "clientMessageId", nextClientMessageId)));
        var nextFrames = receiveChatEvents(senderEvents, 2);
        assertThat(nextFrames).extracting(frame -> frame.path("type").asString())
                .containsExactlyInAnyOrder("SEND_ACK", "MESSAGE");
        var nextAck = nextFrames.stream().filter(frame -> frame.path("type").asString().equals("SEND_ACK"))
                .findFirst().orElseThrow();
        assertThat(nextAck.path("clientMessageId").asString()).isEqualTo(nextClientMessageId.toString());
        assertThat(nextAck.path("messageId").asLong()).isNotEqualTo(firstAck.path("messageId").asLong());

        sender.session.send(chatHeaders(), json.writeValueAsBytes(java.util.Map.of(
                "roomId", roomId, "message", "different content", "clientMessageId", clientMessageId)));
        var error = receiveChatEvents(senderErrors, 1).getFirst();
        assertThat(error.path("errorCode").asString()).isEqualTo("UPDATE_CONFLICT");
        assertThat(error.path("roomId").asLong()).isEqualTo(roomId);
        assertThat(error.path("clientMessageId").asString()).isEqualTo(clientMessageId.toString());
        assertThat(secondSocketErrors.poll(250, TimeUnit.MILLISECONDS)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isEqualTo(2);
    }

    private List<JsonNode> receiveChatEvents(BlockingQueue<String> frames, int count) throws InterruptedException {
        var events = new ArrayList<JsonNode>(count);
        for (int i = 0; i < count; i++) {
            var frame = frames.poll(5, TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            events.add(json.readTree(frame));
        }
        return events;
    }

    private void registerPushDevice(UUID session, String token) {
        jdbc.update("""
                INSERT INTO push_devices(installation_id, login_session_id, platform, fcm_token, updated_at)
                VALUES (?, ?, 'ANDROID', ?, now())
                """, UUID.randomUUID(), session, token);
    }

    @Test
    void matchBlockRejectsBothSendersWithoutSavingOrQueuingPush() throws Exception {
        registerPushDevice(aliceSession, "alice-device");
        registerPushDevice(bobSession, "bob-device");
        var alice = connect(access(ALICE, aliceSession));
        var bob = connect(access(BOB, bobSession));
        var aliceErrors = subscribe(alice, ALICE, "/user/queue/chat-errors");
        var bobErrors = subscribe(bob, BOB, "/user/queue/chat-errors");
        var bobEvents = subscribe(bob, BOB, "/user/queue/chat-events");

        userBlocks.block(ALICE, BOB);
        ReflectionTestUtils.setField(chatService, "chatPushEnabled", true);
        ReflectionTestUtils.setField(notifications, "pushEnabled", true);
        try {
            sendChat(alice, "blocked sender alice");
            assertThat(aliceErrors.poll(5, TimeUnit.SECONDS)).contains("USER_BLOCKED");
            sendChat(bob, "blocked sender bob");
            assertThat(bobErrors.poll(5, TimeUnit.SECONDS)).contains("USER_BLOCKED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class)).isZero();
            assertThat(bobEvents).isEmpty();

            userBlocks.unblock(ALICE, BOB);
            sendChat(alice, "after unblock");
            assertThat(receiveMessageAndNotification(bobEvents).message().path("message").asString())
                    .isEqualTo("after unblock");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class)).isEqualTo(1);
        } finally {
            ReflectionTestUtils.setField(chatService, "chatPushEnabled", false);
            ReflectionTestUtils.setField(notifications, "pushEnabled", false);
        }
    }

    @Test
    void blockedUserCanJoinExistingRecruitmentRoomAndTheFlagIsPrivate() throws Exception {
        var recruitmentId = recruitmentService.createRecruitment(OUTSIDER, RecruitmentCreateRequestDto.builder()
                .category(RecruitmentCategory.MEAL).title("Block policy test").maxParticipants(2)
                .activityAt(LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(1)).build()).getRecruitmentId();
        recruitmentParticipation.joinRecruitment(ALICE, recruitmentId);
        long groupRoom = chatService.getChatRooms(ALICE).getRooms().stream()
                .filter(room -> room.getType() == ChatRoomType.RECRUITMENT).findFirst().orElseThrow().getRoomId();
        userBlocks.block(ALICE, BOB);

        String aliceToken = access(ALICE, aliceSession);
        String bobToken = access(BOB, bobSession);
        String otherToken = access(OUTSIDER, outsiderSession);
        assertThat(hasBlockedParticipant(aliceToken, groupRoom)).isFalse();
        var alice = connect(aliceToken);
        var aliceEvents = subscribe(alice, ALICE, "/user/queue/chat-events");

        assertThat(request("POST", "/api/recruitments/" + recruitmentId + "/participants", bobToken, null).statusCode())
                .isEqualTo(200);
        assertThat(hasBlockedParticipant(aliceToken, groupRoom)).isTrue();
        assertThat(hasBlockedParticipant(bobToken, groupRoom)).isFalse();
        assertThat(hasBlockedParticipant(otherToken, groupRoom)).isFalse();
        var history = request("GET", "/api/chat/rooms/" + groupRoom + "/messages", aliceToken, null);
        assertThat(history.statusCode()).isEqualTo(200);
        assertThat(json.readTree(history.body()).path("data").has("hasBlockedParticipant")).isFalse();

        var bob = connect(access(BOB, bobSession));
        var other = connect(access(OUTSIDER, outsiderSession));
        var otherEvents = subscribe(other, OUTSIDER, "/user/queue/chat-events");
        registerPushDevice(aliceSession, "alice-group-device");
        registerPushDevice(outsiderSession, "other-group-device");
        ReflectionTestUtils.setField(chatService, "chatPushEnabled", true);
        ReflectionTestUtils.setField(notifications, "pushEnabled", true);
        try {
            bob.session.send(chatHeaders(), ("{\"roomId\":" + groupRoom + ",\"message\":\"group update\"}")
                    .getBytes(StandardCharsets.UTF_8));
            assertThat(receiveMessageAndNotification(aliceEvents).message().path("message").asString())
                    .isEqualTo("group update");
            assertThat(receiveMessageAndNotification(otherEvents).message().path("message").asString())
                    .isEqualTo("group update");
            assertThat(chatService.getTotalUnreadCountValue(ALICE)).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT recipient_id FROM push_jobs", Long.class))
                    .containsExactlyInAnyOrder(ALICE, OUTSIDER);
        } finally {
            ReflectionTestUtils.setField(chatService, "chatPushEnabled", false);
            ReflectionTestUtils.setField(notifications, "pushEnabled", false);
        }

        recruitmentParticipation.leaveRecruitment(BOB, recruitmentId);
        assertThat(hasBlockedParticipant(aliceToken, groupRoom)).isFalse();

        jdbc.update("UPDATE chat_rooms SET close_at = ? WHERE id = ?",
                LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusSeconds(1), groupRoom);
        assertThat(chatService.getChatRooms(ALICE).getRooms().stream()
                .filter(room -> room.getRoomId().equals(groupRoom)).findFirst().orElseThrow().getStatus())
                .isEqualTo(ChatRoomStatus.CLOSED);
        assertThatThrownBy(() -> chatService.sendMessage(groupRoom, ALICE, "after expiry"))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CHAT_ROOM_CLOSED));
    }

    private boolean hasBlockedParticipant(String token, long groupRoom) throws Exception {
        var response = request("GET", "/api/chat/rooms", token, null);
        assertThat(response.statusCode()).isEqualTo(200);
        for (var room : json.readTree(response.body()).path("data").path("rooms")) {
            if (room.path("roomId").asLong() == groupRoom) {
                var flag = room.path("recruitment").path("hasBlockedParticipant");
                assertThat(flag.isBoolean()).isTrue();
                return flag.asBoolean();
            }
        }
        throw new AssertionError("Recruitment chat room missing from the response: " + groupRoom);
    }

    @Test
    void webSocketAuthenticationLoadsSessionAndAccountInOneSelect() {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        try {
            assertThat(authentication.authenticate(access(ALICE, aliceSession)).userId()).isEqualTo(ALICE);
            assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    @AfterEach
    void closeSockets() {
        try {
            for (Connection connection : connections) {
                if (connection.session == null || !connection.session.isConnected()) {
                    continue;
                }
                try {
                    connection.session.disconnect();
                } catch (MessageDeliveryException exception) {
                    // The broker can close the socket between the connection check and DISCONNECT.
                    if (!(exception.getCause() instanceof IllegalStateException cause) || cause.getMessage() == null) {
                        throw exception;
                    }
                    String message = cause.getMessage();
                    if (!message.equals("Message will not be sent because the WebSocket session has been closed")
                            && !message.endsWith("may be called on a closed session")) {
                        throw exception;
                    }
                }
            }
        } finally {
            clients.forEach(WebSocketStompClient::stop);
        }
    }

    @Test
    void brokerSendForgeryIsRejectedAndExistingSubscriberReceivesNothing() throws Exception {
        var receiver = connect(access(BOB, bobSession));
        String destination = "/queue/user/" + hashIds.encode(BOB);
        BlockingQueue<String> received = subscribe(receiver, BOB, "/user/queue/chat-events");
        var attacker = connect(access(ALICE, aliceSession));

        attacker.session.send(destination, "forged-notification".getBytes(StandardCharsets.UTF_8));

        String error = attacker.errors.poll(3, TimeUnit.SECONDS);
        assertThat(received.poll(300, TimeUnit.MILLISECONDS)).as("subscriber must not receive forged data").isNull();
        assertThat(error).contains("INVALID_WEBSOCKET_DESTINATION");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isZero();
    }

    @Test
    void rawServerMessageFrameCannotBypassClientSendRestrictions() throws Exception {
        var receiver = connect(access(BOB, bobSession));
        String destination = "/queue/user/" + hashIds.encode(BOB);
        var received = subscribe(receiver, BOB, "/user/queue/chat-events");
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        var rawClient = new StandardWebSocketClient();
        var raw = rawClient.execute(new TextWebSocketHandler() {
            @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                frames.add(message.getPayload());
            }
        }, new WebSocketHttpHeaders(), URI.create("ws://localhost:" + port + "/ws/chat/websocket"))
                .get(5, TimeUnit.SECONDS);
        try {
            raw.sendMessage(new TextMessage("STOMP\naccept-version:1.2\nhost:localhost\nAuthorization:Bearer "
                    + access(ALICE, aliceSession) + "\n\n\0"));
            assertThat(frames.poll(5, TimeUnit.SECONDS)).startsWith("CONNECTED");
            raw.sendMessage(new TextMessage("MESSAGE\ndestination:" + destination
                    + "\nsubscription:forged\nmessage-id:forged\n\nforged-notification\0"));
            assertThat(frames.poll(5, TimeUnit.SECONDS)).contains("INVALID_WEBSOCKET_DESTINATION");
            assertThat(received.poll(300, TimeUnit.MILLISECONDS)).isNull();
        } finally {
            if (raw.isOpen()) raw.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/room/1", "/user/queue/chat-errors", "/app/chat/send/extra"})
    void otherBrokerAndSimilarApplicationDestinationsAreRejectedOverRealConnection(String destination) throws Exception {
        var attacker = connect(access(ALICE, aliceSession));
        attacker.session.send(destination, "forged".getBytes(StandardCharsets.UTF_8));
        assertThat(attacker.errors.poll(5, TimeUnit.SECONDS)).contains("INVALID_WEBSOCKET_DESTINATION");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isZero();
    }

    @Test
    void normalApplicationSendStillDeliversRoomMessageAndPersonalNotification() throws Exception {
        var receiver = connect(access(BOB, bobSession));
        var roomMessages = subscribe(receiver, BOB, "/user/queue/chat-events");
        var sender = connect(access(ALICE, aliceSession));
        var senderEvents = subscribe(sender, ALICE, "/user/queue/chat-events");
        var outsider = connect(access(OUTSIDER, outsiderSession));
        var outsiderEvents = subscribe(outsider, OUTSIDER, "/user/queue/chat-events");

        sendChat(sender, "hello");

        var frames = receiveMessageAndNotification(roomMessages);
        var event = frames.message();
        var notification = frames.notification();
        assertThat(event.path("message").asString()).isEqualTo("hello");
        assertThat(event.path("senderId").asString()).isEqualTo(hashIds.encode(ALICE));
        assertThat(event.path("senderName").asString()).isEqualTo("user-" + ALICE);
        assertThat(event.has("unreadCount")).isFalse();
        assertThat(event.path("isRead").isBoolean()).isTrue();
        assertThat(event.path("isRead").asBoolean()).isFalse();
        assertThat(notification.path("unreadCount").asInt()).isEqualTo(1);
        assertThat(notification.path("totalUnreadCount").asInt()).isEqualTo(1);
        assertThat(notification.has("message")).isFalse();
        assertThat(senderEvents.poll(5, TimeUnit.SECONDS)).contains("hello");
        assertThat(readChat(roomId, event.path("messageId").asLong(), access(BOB, bobSession))).isEqualTo(200);
        assertThat(senderEvents.poll(5, TimeUnit.SECONDS)).contains("\"type\":\"READ\"");
        assertThat(roomMessages.poll(5, TimeUnit.SECONDS)).contains("\"type\":\"READ\"");
        assertThat(outsiderEvents.poll(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(senderEvents).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isEqualTo(1);
    }

    @Test
    void singleSubscriptionCarriesUnreadCountsEvenWhenChatPushIsOff() throws Exception {
        registerPushDevice(bobSession, "opted-out-member-device");
        jdbc.update("INSERT INTO notification_preferences (user_id, chat) VALUES (?, false)", BOB);
        ReflectionTestUtils.setField(chatService, "chatPushEnabled", true);
        try {
            var receiver = connect(access(BOB, bobSession));
            var roomMessages = subscribe(receiver, BOB, "/user/queue/chat-events");
            var sender = connect(access(ALICE, aliceSession));
            var senderEvents = subscribe(sender, ALICE, "/user/queue/chat-events");

            sendChat(sender, "single subscription");

            var frames = receiveMessageAndNotification(roomMessages);
            var event = frames.message();
            assertThat(event.path("message").asString()).isEqualTo("single subscription");
            assertThat(frames.notification().path("unreadCount").asInt()).isEqualTo(1);
            assertThat(frames.notification().path("totalUnreadCount").asInt()).isEqualTo(1);
            assertThat(event.path("senderName").asString()).isEqualTo("user-" + ALICE);
            assertThat(senderEvents.poll(5, TimeUnit.SECONDS)).contains("single subscription");
            assertThat(readChat(roomId, event.path("messageId").asLong(), access(BOB, bobSession))).isEqualTo(200);
            assertThat(roomMessages.poll(5, TimeUnit.SECONDS)).contains("\"type\":\"READ\"");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class)).isZero();
        } finally {
            ReflectionTestUtils.setField(chatService, "chatPushEnabled", false);
        }
    }

    @Test
    void removedRecruitmentMemberStopsReceivingEventsOnBothOpenSockets() throws Exception {
        var recruitmentId = recruitmentService.createRecruitment(ALICE, RecruitmentCreateRequestDto.builder()
                .category(RecruitmentCategory.MEAL).title("Group chat test").maxParticipants(2)
                .activityAt(LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(1)).build()).getRecruitmentId();
        long groupRoom = chatService.getChatRooms(ALICE).getRooms().stream()
                .filter(room -> room.getType() == ChatRoomType.RECRUITMENT).findFirst().orElseThrow().getRoomId();
        chatService.sendMessage(groupRoom, ALICE, "history before join");
        recruitmentParticipation.joinRecruitment(BOB, recruitmentId);
        recruitmentParticipation.joinRecruitment(OUTSIDER, recruitmentId);
        assertThat(chatService.getTotalUnreadCountValue(BOB)).isZero();
        assertThat(chatService.getMessages(groupRoom, BOB, null, 10).getMessages()).hasSize(1);

        var host = connect(access(ALICE, aliceSession));
        var hostOtherDevice = connect(access(ALICE, aliceSession));
        var removed = connect(access(BOB, bobSession));
        var removedOtherDevice = connect(access(BOB, bobSession));
        String events = "/user/queue/chat-events";
        var hostEvents = subscribe(hostOtherDevice, ALICE, events);
        var removedEvents = subscribe(removed, BOB, events);
        var removedOtherEvents = subscribe(removedOtherDevice, BOB, events);
        var chatErrors = subscribe(removed, BOB, "/user/queue/chat-errors");
        host.session.send(chatHeaders(), ("{\"roomId\":" + groupRoom + ",\"message\":\"before removal\"}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(hostEvents.poll(5, TimeUnit.SECONDS)).contains("before removal");
        var before = receiveMessageAndNotification(removedEvents);
        var beforeOtherDevice = receiveMessageAndNotification(removedOtherEvents);
        assertThat(before.message().path("message").asString()).isEqualTo("before removal");
        assertThat(before.notification().path("unreadCount").asInt()).isEqualTo(1);
        assertThat(beforeOtherDevice).isEqualTo(before);

        recruitmentParticipation.removeParticipant(ALICE, recruitmentId, RecruitmentParticipantRemoveRequestDto.builder()
                .targetUserId(hashIds.encode(BOB)).removalReason("Group test removal").build());

        host.session.send(chatHeaders(), ("{\"roomId\":" + groupRoom + ",\"message\":\"after removal\"}")
                .getBytes(StandardCharsets.UTF_8));
        String after = hostEvents.poll(5, TimeUnit.SECONDS);
        assertThat(after).contains("after removal");
        long messageId = json.readTree(after).path("messageId").asLong();
        assertThat(readChat(groupRoom, messageId, access(OUTSIDER, outsiderSession))).isEqualTo(200);
        assertThat(hostEvents.poll(5, TimeUnit.SECONDS)).contains("\"type\":\"READ\"");

        assertThat(request("GET", "/api/chat/rooms/" + groupRoom + "/messages", access(BOB, bobSession), null).statusCode())
                .isEqualTo(403);
        removed.session.send(chatHeaders(), ("{\"roomId\":" + groupRoom + ",\"message\":\"removed sender\"}")
                .getBytes(StandardCharsets.UTF_8));
        assertThat(chatErrors.poll(5, TimeUnit.SECONDS)).contains("NOT_CHAT_PARTICIPANT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages WHERE room_id = ?", Long.class, groupRoom))
                .isEqualTo(3);
        assertThat(removedEvents.poll(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(removedOtherEvents).isEmpty();
        sendChat(host, "other room still works");
        var otherRoom = receiveMessageAndNotification(removedEvents);
        assertThat(otherRoom.message().path("message").asString()).isEqualTo("other room still works");
        assertThat(otherRoom.message().path("roomId").asLong()).isEqualTo(roomId);
        assertThat(receiveMessageAndNotification(removedOtherEvents)).isEqualTo(otherRoom);
    }

    @Test
    void refreshedAccessTokenCanOpenWebSocketWithoutRevokingExistingSession() throws Exception {
        var existing = connect(access(ALICE, aliceSession));
        var refreshed = request("POST", "/api/auth/refresh", null, "refreshToken=alice-refresh");
        assertThat(refreshed.statusCode()).isEqualTo(200);
        String token = json.readTree(refreshed.body()).path("data").path("accessToken").asString();

        var renewed = connect(token);

        assertThat(renewed.session.isConnected()).isTrue();
        assertThat(existing.session.isConnected()).isTrue();
        assertThat(authentication.authenticate(token).sessionId()).isEqualTo(aliceSession);
    }

    @Test
    void nonParticipantCannotSendToRoomThroughApplication() throws Exception {
        var outsider = connect(access(OUTSIDER, outsiderSession));
        var errors = subscribe(outsider, OUTSIDER, "/user/queue/chat-errors");
        sendChat(outsider, "not-allowed");
        var error = receiveChatEvents(errors, 1).getFirst();
        assertThat(error.path("errorCode").asString()).isEqualTo("NOT_CHAT_PARTICIPANT");
        assertThat(error.path("roomId").asLong()).isEqualTo(roomId);
        assertThat(error.has("clientMessageId")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing-session", "revoked", "other-owner", "malformed-uuid", "short-uuid",
            "session-expired", "jwt-expired", "bad-signature", "wrong-type", "invalid-subject", "missing-sid"})
    void invalidSessionCannotConnect(String scenario) throws Exception {
        String sid = switch (scenario) {
            case "missing-session" -> UUID.randomUUID().toString();
            case "other-owner" -> bobSession.toString();
            case "malformed-uuid" -> "invalid-uuid";
            case "short-uuid" -> "1-1-1-1-1";
            case "missing-sid" -> null;
            default -> aliceSession.toString();
        };
        if (scenario.equals("revoked")) jdbc.update("UPDATE login_sessions SET revoked_at=now() WHERE id=?", aliceSession);
        if (scenario.equals("session-expired")) jdbc.update("UPDATE login_sessions SET expires_at=? WHERE id=?",
                LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusMinutes(1), aliceSession);
        String token = customToken(scenario.equals("invalid-subject") ? "invalid-id" : hashIds.encode(ALICE),
                sid, scenario.equals("wrong-type") ? "refresh" : "access",
                Instant.now().plusSeconds(scenario.equals("jwt-expired") ? -60 : 900),
                scenario.equals("bad-signature") ? "different-test-secret-with-at-least-32-bytes" : SECRET);
        assertThatThrownBy(() -> connect(token)).isInstanceOf(ExecutionException.class);
        assertThat(connections.getLast().errors.poll(3, TimeUnit.SECONDS)).contains("WEBSOCKET_UNAUTHORIZED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"logout-send", "logout-subscribe", "jwt-expired", "session-expired", "banned", "withdrawn",
            "owner-changed", "stale-send", "stale-subscribe"})
    void existingConnectionRevalidatesSessionAndExpiry(String change) throws Exception {
        Instant expiry = Instant.now().plusSeconds(change.equals("jwt-expired") ? 4 : 900);
        var connection = connect(customToken(hashIds.encode(ALICE), aliceSession.toString(), "access", expiry, SECRET));
        var receiver = connect(access(BOB, bobSession));
        var messages = subscribe(receiver, BOB, "/user/queue/chat-events");
        switch (change) {
            case "stale-send", "stale-subscribe" -> jdbc.update(
                    "UPDATE privacy_consents SET profile_collection_status='WITHDRAWN' WHERE user_id=?", ALICE);
            case "logout-send", "logout-subscribe" -> assertThat(
                    request("POST", "/api/auth/logout", null, "refreshToken=alice-refresh").statusCode()).isEqualTo(200);
            case "jwt-expired" -> await().atMost(Duration.ofSeconds(6)).until(() -> Instant.now().isAfter(expiry));
            case "session-expired" -> jdbc.update("UPDATE login_sessions SET expires_at=? WHERE id=?",
                    LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusMinutes(1), aliceSession);
            case "banned" -> jdbc.update("UPDATE users SET status='BANNED' WHERE id=?", ALICE);
            case "withdrawn" -> jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=?", ALICE);
            case "owner-changed" -> jdbc.update("UPDATE login_sessions SET user_id=? WHERE id=?", BOB, aliceSession);
            default -> throw new IllegalArgumentException(change);
        }
        if (change.endsWith("-subscribe")) {
            connection.session.subscribe("/user/queue/chat-events", discardingHandler());
        } else {
            // A later Authorization header cannot replace CONNECT's authenticated identity/session.
            var headers = chatHeaders();
            headers.add("Authorization", "Bearer " + access(BOB, bobSession));
            headers.add("user", Long.toString(BOB));
            connection.session.send(headers, chatPayload("not-allowed"));
        }
        assertThat(connection.errors.poll(5, TimeUnit.SECONDS)).contains("WEBSOCKET_UNAUTHORIZED");
        assertThat(messages.poll(200, TimeUnit.MILLISECONDS)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class)).isZero();
    }

    @Test
    void revokedConnectionCanStillDisconnectNormally() throws Exception {
        var connection = connect(access(ALICE, aliceSession));
        assertThat(request("POST", "/api/auth/logout", null, "refreshToken=alice-refresh").statusCode()).isEqualTo(200);
        connection.session.disconnect();
        await().atMost(Duration.ofSeconds(5)).until(() -> users.getUser(Long.toString(ALICE)) == null);
        assertThat(connection.errors).isEmpty();
    }

    @Test
    void legacyPersonalSubscriptionIsRejected() throws Exception {
        var connection = connect(access(ALICE, aliceSession));
        connection.session.subscribe("/queue/user/" + hashIds.encode(BOB), discardingHandler());
        assertThat(connection.errors.poll(5, TimeUnit.SECONDS)).contains("INVALID_WEBSOCKET_DESTINATION");
    }

    @Test
    void oldChatNotificationSubscriptionIsRejected() throws Exception {
        var connection = connect(access(ALICE, aliceSession));
        connection.session.subscribe("/user/queue/chat-notifications", discardingHandler());
        assertThat(connection.errors.poll(5, TimeUnit.SECONDS)).contains("INVALID_WEBSOCKET_DESTINATION");
    }

    private MessageAndNotification receiveMessageAndNotification(BlockingQueue<String> frames) throws Exception {
        String firstFrame = frames.poll(5, TimeUnit.SECONDS);
        String secondFrame = frames.poll(5, TimeUnit.SECONDS);
        assertThat(firstFrame).isNotNull();
        assertThat(secondFrame).isNotNull();
        var first = json.readTree(firstFrame);
        var second = json.readTree(secondFrame);
        boolean messageFirst = "MESSAGE".equals(first.path("type").asString());
        var message = messageFirst ? first : second;
        var notification = messageFirst ? second : first;
        assertThat(message.path("type").asString()).isEqualTo("MESSAGE");
        assertThat(notification.path("type").asString()).isEqualTo("NOTIFICATION");
        assertThat(notification.path("messageId")).isEqualTo(message.path("messageId"));
        assertThat(notification.path("roomId")).isEqualTo(message.path("roomId"));
        return new MessageAndNotification(message, notification);
    }

    private record MessageAndNotification(JsonNode message, JsonNode notification) {}

    private int readChat(long targetRoomId, long messageId, String token) throws Exception {
        HttpRequest read = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/chat/rooms/" + targetRoomId + "/read"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"lastReadMessageId\":" + messageId + "}"))
                .timeout(Duration.ofSeconds(5)).build();
        return http.send(read, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void sendChat(Connection connection, String message) {
        connection.session.send(chatHeaders(), chatPayload(message));
    }

    private StompHeaders chatHeaders() {
        var headers = new StompHeaders();
        headers.setDestination("/app/chat/send");
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private byte[] chatPayload(String message) {
        return json.writeValueAsBytes(java.util.Map.of("roomId", roomId, "message", message));
    }

    private StompFrameHandler discardingHandler() {
        return new StompFrameHandler() {
            @Override public Type getPayloadType(StompHeaders headers) { return byte[].class; }
            @Override public void handleFrame(StompHeaders headers, Object payload) {}
        };
    }

    private Connection connect(String token) throws Exception {
        var client = new WebSocketStompClient(new StandardWebSocketClient());
        client.start();
        clients.add(client);
        var connection = new Connection();
        connections.add(connection);
        var headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        connection.session = client.connectAsync("ws://localhost:" + port + "/ws/chat/websocket", new WebSocketHttpHeaders(), headers,
                new StompSessionHandlerAdapter() {
                    @Override public Type getPayloadType(StompHeaders headers) { return byte[].class; }
                    @Override public void handleFrame(StompHeaders headers, Object payload) {
                        connection.errors.add(new String((byte[]) payload, StandardCharsets.UTF_8));
                    }
                }).get(5, TimeUnit.SECONDS);
        return connection;
    }

    private BlockingQueue<String> subscribe(Connection connection, long userId, String destination) {
        long existingSubscriptions = countSubscriptions(userId, destination);
        BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        connection.session.subscribe(destination, new StompFrameHandler() {
            @Override public Type getPayloadType(StompHeaders headers) { return byte[].class; }
            @Override public void handleFrame(StompHeaders headers, Object payload) {
                messages.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        });
        await().atMost(Duration.ofSeconds(5)).until(() -> countSubscriptions(userId, destination) > existingSubscriptions);
        return messages;
    }

    private long countSubscriptions(long userId, String destination) {
        var user = users.getUser(Long.toString(userId));
        return user == null ? 0 : user.getSessions().stream().flatMap(session -> session.getSubscriptions().stream())
                .filter(subscription -> destination.equals(subscription.getDestination())).count();
    }

    private static class Connection {
        StompSession session;
        final BlockingQueue<String> errors = new LinkedBlockingQueue<>();
    }
}
