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
    @Mock private UserBlockService userBlockService;
    @Mock private HashIdsUtils hashIdsUtils;
    @Spy private Clock clock = Clock.system(ZoneId.of("Asia/Seoul"));
    @InjectMocks private MatchingService matchingService;

    private Users low;
    private Users high;
    private MatchRequests pair;

    @BeforeEach
    void setUp() {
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
        when(matchRepository.findByIdsWithoutLock(requester, partner)).thenReturn(Optional.of(pair));

        var contact = matchingService.getConfirmedContact(requester, partner);

        assertThat(contact.getPartnerName()).isEqualTo("name-" + partner);
        assertThat(contact.getPartnerPhoneNumber()).isEqualTo("010-0000-0000");
        verify(userBlockService).validateNotBlocked(requester, partner);
    }

    @Test
    void oneSidedConfirmationDoesNotExposeContact() {
        pair.updateStatusOf(2L, MatchStatus.HEART);
        when(matchRepository.findByIdsWithoutLock(1L, 2L)).thenReturn(Optional.of(pair));

        assertDenied(ErrorCode.FORBIDDEN);
        verifyNoInteractions(userBlockService);
    }

    @Test
    void contactIsDeniedWhileBlockedAndRestoredAfterUnblock() {
        when(matchRepository.findByIdsWithoutLock(1L, 2L)).thenReturn(Optional.of(pair));
        doThrow(new BusinessException(ErrorCode.USER_BLOCKED)).doNothing()
                .when(userBlockService).validateNotBlocked(1L, 2L);

        assertDenied(ErrorCode.USER_BLOCKED);
        assertThat(matchingService.getConfirmedContact(1L, 2L).getPartnerName()).isEqualTo("name-2");
        assertThat(pair.isConfirmed()).isTrue();
    }

    @Test
    void contactIsDeniedWhileBannedAndRestoredAfterUnban() {
        when(matchRepository.findByIdsWithoutLock(1L, 2L)).thenReturn(Optional.of(pair));
        high.ban();
        assertDenied(ErrorCode.FORBIDDEN);

        high.unban();
        assertThat(matchingService.getConfirmedContact(1L, 2L).getPartnerName()).isEqualTo("name-2");
        assertThat(pair.isConfirmed()).isTrue();
    }

    @Test
    void confirmedWithdrawalDeniesContactEvenIfDetailsAreStillLoaded() {
        when(matchRepository.findByIdsWithoutLock(1L, 2L)).thenReturn(Optional.of(pair));
        high.withdraw();
        pair.closeForWithdrawal(2L, LocalDateTime.now(clock));

        assertDenied(ErrorCode.FORBIDDEN);
        assertThat(pair.isConfirmed()).isTrue();
        verifyNoInteractions(userBlockService);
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
