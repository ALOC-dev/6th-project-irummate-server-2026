package com.irummate.domain.matching.service;

import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.chat.entity.ChatRoom;
import com.irummate.domain.chat.service.ChatService;
import com.irummate.domain.matching.entity.MatchRequests;
import com.irummate.domain.matching.entity.MatchStatus;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.survey.entity.UserPreferences;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MatchingCertificationTest {
    @Mock private MatchRepository matchRepository;
    @Mock private UserPreferencesRepository userPreferencesRepository;
    @Mock private CertificationRepository certificationRepository;
    @Mock private UsersRepository usersRepository;
    @Mock private ChatService chatService;
    @Mock private NotificationService notificationService;
    @Mock private HashIdsUtils hashIdsUtils;
    @Mock private EntityManager entityManager;
    @Mock private Query timeoutQuery;
    @Spy private Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));
    @Mock private com.irummate.domain.privacy.service.PrivacyConsentService consentService;
    @InjectMocks private MatchingService matchingService;

    private MatchRequests pair;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(matchingService, "consentService", consentService);
        var permissions = new com.irummate.domain.privacy.service.PrivacyConsentService.Eligibility(java.util.Map.of(
                com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION, 1L,
                com.irummate.domain.privacy.entity.ConsentType.SURVEY_COLLECTION, 2L,
                com.irummate.domain.privacy.entity.ConsentType.MATCH_PROFILE_PROVISION, 3L));
        lenient().when(consentService.eligibility(anyList())).thenReturn(java.util.Map.of(1L, permissions, 2L, permissions));
        ReflectionTestUtils.setField(matchingService, "entityManager", entityManager);
        when(entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'"))
                .thenReturn(timeoutQuery);

        Users me = Users.builder().oauthId("me").nickname("me").build();
        Users receiver = Users.builder().oauthId("receiver").nickname("receiver").build();
        ReflectionTestUtils.setField(me, "id", 1L);
        ReflectionTestUtils.setField(receiver, "id", 2L);
        pair = MatchRequests.builder().id(10L).userLow(me).userHigh(receiver)
                .userLowPreferences(UserPreferences.builder().userId(1L).isCompleted(true).build())
                .userHighPreferences(UserPreferences.builder().userId(2L).isCompleted(true).build())
                .userLowStatus(MatchStatus.RECOMMENDED).userHighStatus(MatchStatus.NONE).build();
        when(matchRepository.findByIds(1L, 2L)).thenReturn(Optional.of(pair));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void heartAndConfirmRejectReceiverWithoutValidCertification(boolean confirm) {
        prepareAction(confirm);
        MatchStatus before = pair.getStatusOf(1L);
        when(certificationRepository.existsApprovedCertification(
                eq(2L), eq(SemesterUtils.currentSemester()), any(LocalDateTime.class))).thenReturn(false);

        BusinessException exception = assertThrows(BusinessException.class, () -> {
            if (confirm) matchingService.confirm(1L, 2L);
            else matchingService.heart(1L, 2L);
        });

        assertThat(exception.getErrorCode()).isEqualTo(confirm
                ? ErrorCode.NOT_CONFIRMABLE_STATUS : ErrorCode.NOT_HEARTABLE_STATUS);
        assertThat(pair.getStatusOf(1L)).isEqualTo(before);
        verifyNoInteractions(chatService, notificationService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void heartAndConfirmAllowReceiverWithValidCertification(boolean confirm) {
        prepareAction(confirm);
        when(certificationRepository.existsApprovedCertification(
                eq(2L), eq(SemesterUtils.currentSemester()), any(LocalDateTime.class))).thenReturn(true);

        if (confirm) matchingService.confirm(1L, 2L);
        else matchingService.heart(1L, 2L);

        assertThat(pair.getStatusOf(1L)).isEqualTo(confirm ? MatchStatus.FINAL_CONFIRMED : MatchStatus.HEART);
        assertNotification(confirm ? "MATCH_CONFIRM_REQUESTED" : "MATCH_HEART_RECEIVED",
                "MATCHING", null, List.of(2L));
    }

    @Test
    void mutualHeartSendsOnlyChatOpenedNotificationToBothUsers() {
        pair.updateStatusOf(2L, MatchStatus.HEART);
        when(certificationRepository.existsApprovedCertification(
                eq(2L), eq(SemesterUtils.currentSemester()), any(LocalDateTime.class))).thenReturn(true);
        ChatRoom room = ChatRoom.forMatch(pair);
        ReflectionTestUtils.setField(room, "id", 20L);
        when(chatService.createChatRoomIfNotExists(10L)).thenReturn(room);

        matchingService.heart(1L, 2L);

        assertThat(pair.isHeartMatched()).isTrue();
        assertNotification("MATCH_CHAT_OPENED", "CHAT_ROOM", "20", List.of(1L, 2L));
    }

    @Test
    void mutualConfirmationNotifiesOnlyThePartnerWhoAlreadyConfirmed() {
        prepareAction(true);
        pair.updateStatusOf(2L, MatchStatus.FINAL_CONFIRMED);
        when(certificationRepository.existsApprovedCertification(
                eq(2L), eq(SemesterUtils.currentSemester()), any(LocalDateTime.class))).thenReturn(true);

        matchingService.confirm(1L, 2L);

        assertThat(pair.isConfirmed()).isTrue();
        assertNotification("MATCH_CONFIRMED", "MATCHING", null, List.of(2L));
    }

    @Test
    void rejectDoesNotRequireReceiversCertification() {
        matchingService.reject(1L, 2L);

        assertThat(pair.getStatusOf(1L)).isEqualTo(MatchStatus.REJECTED);
        verifyNoInteractions(certificationRepository, notificationService);
        verify(chatService).closeMatchRoomByMatchRequestId(10L);
    }

    @Test
    void senderCanRejectWhileWaitingForPartnerConfirmation() {
        pair.updateStatusOf(1L, MatchStatus.FINAL_CONFIRMED);
        pair.updateStatusOf(2L, MatchStatus.HEART);

        matchingService.reject(1L, 2L);

        assertThat(pair.getStatusOf(1L)).isEqualTo(MatchStatus.REJECTED);
        assertThat(pair.getStatusOf(2L)).isEqualTo(MatchStatus.HEART);
        verify(chatService).closeMatchRoomByMatchRequestId(10L);
    }

    @Test
    void rejectIsBlockedAfterMutualConfirmation() {
        pair.updateStatusOf(1L, MatchStatus.FINAL_CONFIRMED);
        pair.updateStatusOf(2L, MatchStatus.FINAL_CONFIRMED);

        BusinessException exception = assertThrows(BusinessException.class, () -> matchingService.reject(1L, 2L));

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.NOT_REJECTABLE_STATUS);
        assertThat(pair.isConfirmed()).isTrue();
        verifyNoInteractions(chatService);
    }

    // 알림의 수신 대상과 화면 이동 정보가 상태 변경에 맞는지 확인
    private void assertNotification(String type, String targetType, String targetId, List<Long> recipients) {
        var eventCaptor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(notificationService).publish(eventCaptor.capture(), eq(recipients));
        verifyNoMoreInteractions(notificationService);

        NotificationEvent event = eventCaptor.getValue();
        assertThat(event.category()).isEqualTo(NotificationCategory.MATCHING);
        assertThat(event.type()).isEqualTo(type);
        assertThat(event.sourceId()).isEqualTo("10");
        assertThat(event.targetType()).isEqualTo(targetType);
        assertThat(event.targetId()).isEqualTo(targetId);
    }

    private void prepareAction(boolean confirm) {
        if (confirm) {
            pair.updateStatusOf(1L, MatchStatus.HEART);
            pair.updateStatusOf(2L, MatchStatus.HEART);
            when(userPreferencesRepository.findAllByIdsForUpdate(List.of(1L, 2L)))
                    .thenReturn(List.of(
                            pair.getUserLowPreferences(),
                            pair.getUserHighPreferences()));
        }
    }
}
