package com.irummate.domain.user.service;

import com.irummate.domain.auth.repository.LoginSessionRepository;
import com.irummate.domain.auth.service.AppleCredentialService;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.user.entity.*;
import com.irummate.domain.user.repository.*;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.matching.repository.MatchRepository;
import com.irummate.domain.chat.repository.ChatRoomRepository;
import com.irummate.domain.chat.repository.ChatMessageRepository;
import com.irummate.global.config.KakaoProperties;
import com.irummate.global.exception.*;
import com.irummate.global.s3.S3Utils;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class UserDetailsServiceWithdrawTest {
    @Test void withdrawDeletesFaqDailyQuotaAndUserBlocks() {
        var users=mock(UsersRepository.class); var user=Users.builder().provider(AuthProvider.KAKAO).oauthId("kakao-10").nickname("nick").build();
        when(users.findByIdForUpdate(10L)).thenReturn(Optional.of(user));
        var certs=mock(CertificationRepository.class); var prefs=mock(UserPreferencesRepository.class); var details=mock(UserDetailsRepository.class);
        when(certs.findAllByUser_IdOrderByCreatedAtDesc(10L)).thenReturn(java.util.List.of());
        var matches=mock(MatchRepository.class); when(matches.findAllForWithdrawal(10L)).thenReturn(java.util.List.of());
        var rooms=mock(ChatRoomRepository.class); when(rooms.findMatchRoomsByParticipantId(10L)).thenReturn(java.util.List.of());
        when(prefs.existsById(10L)).thenReturn(false); when(details.existsById(10L)).thenReturn(false);
        var privacy=mock(com.irummate.domain.privacy.repository.PrivacyConsentsRepository.class); when(privacy.existsById(10L)).thenReturn(false);
        var service=new UserDetailsService(users,mock(NicknameService.class),mock(AppleCredentialService.class),mock(com.irummate.domain.privacy.service.PrivacyConsentService.class),details,mock(LoginSessionRepository.class),certs,prefs,matches,rooms,mock(ChatMessageRepository.class),mock(com.irummate.domain.recruitment.service.RecruitmentAccountCleanupService.class),mock(S3Utils.class),mock(KakaoProperties.class),mock(org.springframework.web.client.RestTemplate.class),mock(com.irummate.domain.notification.repository.PushDeviceRepository.class),mock(com.irummate.domain.notification.repository.NotificationRepository.class),privacy,mock(com.irummate.domain.privacy.repository.ConsentHistoryRepository.class),mock(PhoneVerificationService.class));
        var quota=mock(com.irummate.domain.chatbot.service.FaqDailyQuota.class); var blocks=mock(com.irummate.domain.block.repository.UserBlockRepository.class);
        ReflectionTestUtils.setField(service,"faqDailyQuota",quota); ReflectionTestUtils.setField(service,"userBlockRepository",blocks); ReflectionTestUtils.setField(service,"effects",mock(com.irummate.domain.privacy.service.ConsentEffects.class));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.withdraw(10L);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(quota).deleteByUserId(10L); verify(blocks).deleteAllByUserId(10L); assertThat(user.isWithdrawn()).isTrue();
    }
    @Test void bannedUserCannotWithdraw() {
        var users=mock(UsersRepository.class); var sessions=mock(LoginSessionRepository.class); var certs=mock(CertificationRepository.class);
        var banned=Users.builder().provider(AuthProvider.KAKAO).oauthId("kakao-123").nickname("nick").build(); banned.ban();
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(banned));
        var service=new UserDetailsService(users,mock(NicknameService.class),mock(AppleCredentialService.class),mock(com.irummate.domain.privacy.service.PrivacyConsentService.class),mock(UserDetailsRepository.class),sessions,certs,mock(UserPreferencesRepository.class),mock(MatchRepository.class),mock(ChatRoomRepository.class),mock(ChatMessageRepository.class),mock(com.irummate.domain.recruitment.service.RecruitmentAccountCleanupService.class),mock(S3Utils.class),mock(KakaoProperties.class),mock(org.springframework.web.client.RestTemplate.class),mock(PhoneVerificationService.class));
        assertThatThrownBy(()->service.withdraw(1L)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_BANNED));
        assertThat(banned.getOauthId()).isEqualTo("kakao-123"); assertThat(banned.getStatus()).isEqualTo(UserStatus.BANNED); verifyNoInteractions(sessions,certs);
    }
}


