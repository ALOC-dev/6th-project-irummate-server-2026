package com.irummate.domain.privacy.service;

import com.irummate.domain.privacy.entity.ConsentChoice;
import com.irummate.domain.privacy.dto.ConsentsResponse.ConsentView;
import com.irummate.domain.privacy.entity.ConsentHistory;
import com.irummate.domain.privacy.entity.ConsentType;
import com.irummate.domain.privacy.entity.PrivacyConsents;
import com.irummate.domain.privacy.repository.ConsentHistoryRepository;
import com.irummate.domain.privacy.repository.PrivacyConsentsRepository;

import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.irummate.domain.privacy.entity.ConsentChoice.Action.*;
import static com.irummate.domain.privacy.entity.ConsentChoice.Status.WITHDRAWN;
import static com.irummate.domain.privacy.entity.ConsentType.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PrivacyConsentServiceTest {
    private static final long USER_ID = 42L;
    private static final Instant NOW = Instant.parse("2026-11-21T01:00:00Z");
    private final UsersRepository users = mock(UsersRepository.class);
    private final PrivacyConsentsRepository consents = mock(PrivacyConsentsRepository.class);
    private final ConsentHistoryRepository history = mock(ConsentHistoryRepository.class);
    private final PrivacyConsentService service =
            new PrivacyConsentService(users, consents, history, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void decliningAiDuringOnboardingStillAllowsProfileRegistration() {
        allowMember();

        service.submitOnboarding(USER_ID, true, "1.0", true, "1.0", false, "1.0");

        var current = ArgumentCaptor.forClass(PrivacyConsents.class);
        verify(consents).save(current.capture());
        when(consents.findById(USER_ID)).thenReturn(Optional.of(current.getValue()));
        assertDoesNotThrow(() -> service.requireProfileConsent(USER_ID));
        assertEquals("DECLINED", service.findMyConsents(USER_ID).get(1).status());
        verify(history, times(3)).save(any(ConsentHistory.class));
    }

    @Test
    void mismatchedAiDocumentDoesNotWriteEitherChoice() {
        allowMember();

        var failure = assertThrows(BusinessException.class,
                () -> service.submitOnboarding(USER_ID, true, "1.0", true, "1.0", false, "2.0"));

        assertEquals(ErrorCode.CONSENT_VERSION_CONFLICT, failure.getErrorCode());
        verify(consents, never()).save(any());
        verifyNoInteractions(history);
    }

    @Test
    void replayingOnboardingDoesNotUndoLaterAiWithdrawal() {
        allowMember();
        var current = new PrivacyConsents(USER_ID);
        current.change(AI_CERT_TRAINING, new ConsentChoice(WITHDRAWN, "1.0", NOW));
        when(consents.findById(USER_ID)).thenReturn(Optional.of(current));
        when(history.findFirstByUserIdAndConsentTypeOrderByIdAsc(USER_ID, PROFILE_COLLECTION))
                .thenReturn(Optional.of(new ConsentHistory(USER_ID, PROFILE_COLLECTION, AGREE, "1.0", NOW)));
        when(history.findFirstByUserIdAndConsentTypeOrderByIdAsc(USER_ID, AI_CERT_TRAINING))
                .thenReturn(Optional.of(new ConsentHistory(USER_ID, AI_CERT_TRAINING, AGREE, "1.0", NOW)));

        when(history.findFirstByUserIdAndConsentTypeOrderByIdAsc(USER_ID, TERMS_OF_SERVICE))
                .thenReturn(Optional.of(new ConsentHistory(USER_ID, TERMS_OF_SERVICE, AGREE, "1.0", NOW)));
        service.submitOnboarding(USER_ID, true, "1.0", true, "1.0", true, "1.0");

        assertEquals(WITHDRAWN, current.choice(AI_CERT_TRAINING).status());
        verify(consents, never()).save(any());
        verify(history, never()).save(any());
    }

    @Test
    void requiredReconsentUpdatesOldVersionOnce() {
        allowMember();
        var current = new PrivacyConsents(USER_ID);
        current.change(PROFILE_COLLECTION, new ConsentChoice(ConsentChoice.Status.AGREED, "0.9", NOW));
        when(consents.findById(USER_ID)).thenReturn(Optional.of(current));
        service.agreeRequiredConsent(USER_ID, PROFILE_COLLECTION, AGREE, "1.0");
        service.agreeRequiredConsent(USER_ID, PROFILE_COLLECTION, AGREE, "1.0");
        assertEquals("1.0", current.choice(PROFILE_COLLECTION).documentVersion());
        verify(history, times(1)).save(any());
    }

    @Test
    void legacyMemberCanAgreeMissingTermsButCannotWithdrawThem() {
        allowMember();
        var current = new PrivacyConsents(USER_ID);
        when(consents.findById(USER_ID)).thenReturn(Optional.of(current));
        service.agreeRequiredConsent(USER_ID, TERMS_OF_SERVICE, AGREE, "1.0");
        assertEquals(ConsentChoice.Status.AGREED, current.choice(TERMS_OF_SERVICE).status());
        assertEquals(ErrorCode.CONSENT_NOT_WITHDRAWABLE, assertThrows(BusinessException.class,
                () -> service.agreeRequiredConsent(USER_ID, TERMS_OF_SERVICE, WITHDRAW, null)).getErrorCode());
    }

    @Test
    void withdrawnRequiredConsentCannotBeRestoredAutomatically() {
        allowMember();
        var current = new PrivacyConsents(USER_ID);
        current.change(PROFILE_COLLECTION, new ConsentChoice(WITHDRAWN, "1.0", NOW));
        when(consents.findById(USER_ID)).thenReturn(Optional.of(current));
        assertEquals(ErrorCode.CONSENT_REQUIRES_SUPPORT, assertThrows(BusinessException.class,
                () -> service.agreeRequiredConsent(USER_ID, PROFILE_COLLECTION, AGREE, "1.0")).getErrorCode());
        verifyNoInteractions(history);
    }

    @Test
    void missingTermsPreventsAllOnboardingWrites() {
        assertEquals(ErrorCode.TERMS_CONSENT_REQUIRED, assertThrows(BusinessException.class,
                () -> service.submitOnboarding(USER_ID, false, "1.0", true, "1.0", false, "1.0")).getErrorCode());
        verifyNoInteractions(consents, history);
    }

    @Test
    void usageAnalyticsIsOptionalAndCanBeAgreedWithdrawnAndAgreedAgain() {
        allowMember();
        var saved = recordHistory();

        var undecided = usageAnalytics();
        assertFalse(undecided.required());
        assertEquals("NOT_DECIDED", undecided.status());
        assertEquals("1.0", undecided.currentDocumentVersion());

        service.changeHistoryConsent(USER_ID, USAGE_ANALYTICS, AGREE, "1.0");
        service.changeHistoryConsent(USER_ID, USAGE_ANALYTICS, AGREE, "1.0");
        assertEquals("AGREED", usageAnalytics().status());
        assertEquals("1.0", usageAnalytics().documentVersion());

        service.changeHistoryConsent(USER_ID, USAGE_ANALYTICS, WITHDRAW, null);
        assertEquals("WITHDRAWN", usageAnalytics().status());

        service.changeHistoryConsent(USER_ID, USAGE_ANALYTICS, AGREE, "1.0");
        assertEquals("AGREED", usageAnalytics().status());
        assertEquals(List.of(ConsentChoice.Status.AGREED, WITHDRAWN, ConsentChoice.Status.AGREED),
                saved.stream().map(entry -> entry.choice().status()).toList());
        verify(consents, never()).save(any());
    }

    @Test
    void usageAnalyticsRejectsDeclineAndOtherDocumentVersions() {
        allowMember();
        when(history.findFirstByUserIdAndConsentTypeOrderByIdDesc(USER_ID, USAGE_ANALYTICS)).thenReturn(Optional.empty());

        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.changeHistoryConsent(USER_ID, USAGE_ANALYTICS, DECLINE, "1.0")).getErrorCode());
        assertEquals(ErrorCode.CONSENT_VERSION_CONFLICT, assertThrows(BusinessException.class,
                () -> service.changeHistoryConsent(USER_ID, USAGE_ANALYTICS, AGREE, "2.0")).getErrorCode());
        verify(history, never()).save(any());
    }

    private List<ConsentHistory> recordHistory() {
        var saved = new ArrayList<ConsentHistory>();
        when(history.save(any(ConsentHistory.class))).thenAnswer(call -> {
            saved.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(history.findFirstByUserIdAndConsentTypeOrderByIdDesc(eq(USER_ID), any(ConsentType.class)))
                .thenAnswer(call -> saved.stream().filter(entry -> entry.getConsentType() == call.getArgument(1))
                        .reduce((first, second) -> second));
        return saved;
    }

    private ConsentView usageAnalytics() {
        return service.findMyConsents(USER_ID).stream()
                .filter(view -> view.type() == USAGE_ANALYTICS).findFirst().orElseThrow();
    }

    private void allowMember() {
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(mock(Users.class)));
    }
}
