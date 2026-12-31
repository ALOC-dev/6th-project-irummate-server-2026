package com.irummate.domain.matching.service;

import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.matching.dto.MatchCardStatus;
import com.irummate.domain.matching.entity.MatchRequests;
import com.irummate.domain.matching.entity.MatchStatus;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.survey.entity.UserPreferences;
import com.irummate.domain.user.entity.UserDetails;
import com.irummate.domain.user.entity.Users;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MatchingContactAndWithdrawalTest {
    @Mock private MatchRepository matchRepository;
    @Mock private com.irummate.domain.certification.repository.CertificationRepository certificationRepository;
    @Mock private UserBlockService userBlockService;
    @Mock private HashIdsUtils hashIdsUtils;
    @Spy private Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));
    @Mock private com.irummate.domain.privacy.service.PrivacyConsentService consentService;
    @Mock private com.irummate.domain.privacy.service.ContactConsentService contactConsent;
    @InjectMocks private MatchingService matchingService;

    private Users low;
    private Users high;
    private MatchRequests pair;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(matchingService, "consentService", consentService);
        ReflectionTestUtils.setField(matchingService, "contactConsent", contactConsent);
        low = user(1L);
        high = user(2L);
        pair = MatchRequests.builder().userLow(low).userHigh(high)
                .userLowPreferences(UserPreferences.builder().userId(1L).isMatched(true).build())
                .userHighPreferences(UserPreferences.builder().userId(2L).isMatched(true).build())
                .userLowStatus(MatchStatus.FINAL_CONFIRMED).userHighStatus(MatchStatus.FINAL_CONFIRMED)
                .matchPercentage(85.0).build();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void confirmedContactReturnsExistingResponseForEitherPartner(boolean lowRequests) {
        Long requester = lowRequests ? 1L : 2L;
        Long partner = lowRequests ? 2L : 1L;
        when(contactConsent.authorize(requester, partner)).thenReturn(lowRequests ? high : low);

        var contact = matchingService.getConfirmedContact(requester, partner);

        assertThat(contact.getPartnerName()).isEqualTo("name-" + partner);
        assertThat(contact.getPartnerPhoneNumber()).isEqualTo("010-0000-0000");
        verify(contactConsent).authorize(requester, partner);
    }

    @Test
    void unavailableContactIsNeverReturned() {
        when(contactConsent.authorize(1L, 2L)).thenThrow(new BusinessException(ErrorCode.CONTACT_UNAVAILABLE));
        assertDenied(ErrorCode.CONTACT_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void withdrawnConfirmedPartnerKeepsAnonymousCardAndDetachesOnlyTheirSurvey(boolean lowWithdraws) {
        Users withdrawn = lowWithdraws ? low : high;
        Users remaining = lowWithdraws ? high : low;
        Long withdrawnId = withdrawn.getId();
        Long remainingId = remaining.getId();
        withdrawn.withdraw();
        pair.closeForWithdrawal(withdrawnId, LocalDateTime.now(clock));
        // 실제 탈퇴와 마찬가지로 상세 정보·설문이 없는 경우에도 카드가 유지되어야 한다.
        ReflectionTestUtils.setField(withdrawn, "userDetails", null);
        when(matchRepository.findAllVisibleByUserId(eq(remainingId), any(), any())).thenReturn(List.of(pair));
        var permissions = new com.irummate.domain.privacy.service.PrivacyConsentService.Eligibility(java.util.Map.of(
                com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION, 1L,
                com.irummate.domain.privacy.entity.ConsentType.SURVEY_COLLECTION, 2L,
                com.irummate.domain.privacy.entity.ConsentType.MATCH_PROFILE_PROVISION, 3L));
        when(consentService.eligibility(anyList())).thenReturn(java.util.Map.of(remainingId, permissions));
        when(hashIdsUtils.encode(withdrawnId)).thenReturn("withdrawn-id");

        assertThat(pair.isConfirmed()).isTrue();
        assertThat(pair.getClosedAt()).isNull();
        assertThat(lowWithdraws ? pair.getUserLowPreferences() : pair.getUserHighPreferences()).isNull();
        assertThat((lowWithdraws ? pair.getUserHighPreferences() : pair.getUserLowPreferences()).getIsMatched()).isTrue();
        var card = matchingService.getMatchingStatus(remainingId).getFirst();
        assertThat(card.getUserId()).isEqualTo("withdrawn-id");
        assertThat(card.getName()).isEqualTo("탈퇴한 사용자");
        assertThat(card.isWithdrawn()).isTrue();
        assertThat(card.getMatchStatus()).isEqualTo(MatchCardStatus.FINAL_CONFIRMED);
        assertThat(card.getAge()).isNull();
        assertThat(card.getGender()).isNull();
        assertThat(card.getDepartment()).isNull();
        assertThat(card.getImageUrl()).isNull();
        assertThat(card.getIntroduce()).isNull();
        assertThat(card.getSmokingStatus()).isNull();
        assertThat(card.getMatchPercentage()).isNull();
        assertThat(card.getPreferredAnswers()).isEmpty();
    }

    @Test
    void withdrawalStillClosesUnconfirmedRelationships() {
        pair.updateStatusOf(2L, MatchStatus.HEART);
        LocalDateTime now = LocalDateTime.now(clock);
        pair.closeForWithdrawal(1L, now);

        assertThat(pair.getUserLowStatus()).isEqualTo(MatchStatus.CLOSED);
        assertThat(pair.getUserHighStatus()).isEqualTo(MatchStatus.HEART);
        assertThat(pair.getClosedAt()).isEqualTo(now);
        assertThat(pair.getUserLowPreferences()).isNull();
        assertThat(pair.getUserHighPreferences()).isNotNull();
    }

    @Test
    void missingPartnerApprovalSuppressesProfileEvenWithBothConsents() {
        var permissions = new com.irummate.domain.privacy.service.PrivacyConsentService.Eligibility(java.util.Map.of(
                com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION, 1L,
                com.irummate.domain.privacy.entity.ConsentType.SURVEY_COLLECTION, 2L,
                com.irummate.domain.privacy.entity.ConsentType.MATCH_PROFILE_PROVISION, 3L));
        when(matchRepository.findAllVisibleByUserId(eq(1L), any(), any())).thenReturn(List.of(pair));
        when(consentService.eligibility(anyList())).thenReturn(java.util.Map.of(1L, permissions, 2L, permissions));
        when(certificationRepository.findApprovedUserIds(any(), any(), any())).thenReturn(List.of(1L));
        var card = matchingService.getMatchingStatus(1L).getFirst();
        assertThat(card.getMatchStatus()).isEqualTo(MatchCardStatus.FINAL_CONFIRMED);
        assertThat(card.getMatchPercentage()).isNull();
        assertThat(card.getImageUrl()).isNull();
        assertThat(card.getPreferredAnswers()).isEmpty();
    }

    @Test
    void confirmedPartnerRemainsVisibleWithoutSurveyOrConsentAfterDeletion() {
        when(matchRepository.findAllVisibleByUserId(eq(1L), any(), any())).thenReturn(List.of(pair));
        when(consentService.eligibility(anyList())).thenReturn(java.util.Map.of());
        when(hashIdsUtils.encode(2L)).thenReturn("partner-2");
        var card = matchingService.getMatchingStatus(1L).getFirst();
        assertThat(card.getUserId()).isEqualTo("partner-2");
        assertThat(card.getName()).isEqualTo("nickname-2");
        assertThat(card.getImageUrl()).isNull();
        assertThat(card.getMatchDate()).isNull();
        assertThat(card.isWithdrawn()).isFalse();
        assertThat(card.getMatchStatus()).isEqualTo(MatchCardStatus.FINAL_CONFIRMED);
        assertThat(card.getIntroduce()).isNull();
        assertThat(card.getSmokingStatus()).isNull();
        assertThat(card.getAge()).isNull();
        assertThat(card.getDepartment()).isNull();
        assertThat(card.getPreferredAnswers()).isEmpty();
    }

    private void assertDenied(ErrorCode errorCode) {
        assertThatThrownBy(() -> matchingService.getConfirmedContact(1L, 2L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(errorCode));
    }

    private Users user(Long id) {
        Users user = Users.builder().oauthId("oauth-" + id).nickname("nickname-" + id).build();
        ReflectionTestUtils.setField(user, "id", id);
        ReflectionTestUtils.setField(user, "userDetails", UserDetails.builder()
                .user(user).realName("name-" + id).age(21).gender("FEMALE")
                .department("test").phoneNumber("010-0000-0000").build());
        return user;
    }
}
