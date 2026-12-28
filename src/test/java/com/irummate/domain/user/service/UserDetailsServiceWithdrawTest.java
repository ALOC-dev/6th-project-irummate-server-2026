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

class UserDetailsServiceWithdrawTest {
    @Test void bannedUserCannotWithdraw() {
        var users=mock(UsersRepository.class); var sessions=mock(LoginSessionRepository.class); var certs=mock(CertificationRepository.class);
        var banned=Users.builder().provider(AuthProvider.KAKAO).oauthId("kakao-123").nickname("nick").build(); banned.ban();
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(banned));
        var service=new UserDetailsService(users,mock(NicknameService.class),mock(AppleCredentialService.class),mock(com.irummate.domain.privacy.service.PrivacyConsentService.class),mock(UserDetailsRepository.class),sessions,certs,mock(UserPreferencesRepository.class),mock(MatchRepository.class),mock(ChatRoomRepository.class),mock(ChatMessageRepository.class),mock(com.irummate.domain.recruitment.service.RecruitmentAccountCleanupService.class),mock(S3Utils.class),mock(KakaoProperties.class),mock(org.springframework.web.client.RestTemplate.class));
        assertThatThrownBy(()->service.withdraw(1L)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_BANNED));
        assertThat(banned.getOauthId()).isEqualTo("kakao-123"); assertThat(banned.getStatus()).isEqualTo(UserStatus.BANNED); verifyNoInteractions(sessions,certs);
    }
}


