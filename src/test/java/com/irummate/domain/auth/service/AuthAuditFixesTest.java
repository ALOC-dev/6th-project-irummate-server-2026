package com.irummate.domain.auth.service;

import com.irummate.domain.auth.entity.LoginSession;
import com.irummate.domain.auth.repository.LoginSessionRepository;
import com.irummate.domain.auth.repository.AppleCredentialRepository;
import com.irummate.domain.auth.scheduler.AppleRevocationScheduler;
import com.irummate.domain.user.entity.*;
import com.irummate.domain.user.repository.*;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.global.config.KakaoClientConfig;
import com.irummate.global.config.KakaoProperties;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.s3.S3Utils;
import com.irummate.domain.user.service.UserDetailsService;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthAuditFixesTest {
    @Test void rotatesAndPreservesPreviousHash() {
        Users u = mock(Users.class); LoginSession s = new LoginSession(u, "old", LocalDateTime.now().plusDays(1));
        s.rotate("new", LocalDateTime.now().plusDays(2));
        assertThat(s.getPreviousRefreshTokenHash()).isEqualTo("old");
    }
    @Test void kakaoClientHasConfiguredFactory() {
        RestTemplate t = new KakaoClientConfig().kakaoRestTemplate();
        assertThat(t.getRequestFactory()).isInstanceOf(SimpleClientHttpRequestFactory.class);
    }
    @Test void schedulerContinuesAfterFailure() {
        AppleCredentialRepository r = mock(AppleCredentialRepository.class); AppleCredentialService s = mock(AppleCredentialService.class);
        when(r.findPendingIds(any())).thenReturn(List.of(1L, 2L)); doThrow(RuntimeException.class).when(s).revokePending(1L);
        new AppleRevocationScheduler(r, s).retryPendingRevocations(); verify(s).revokePending(2L);
    }
    @Test void logoutUsesRefreshSessionLookup() {
        LoginSessionRepository repo = mock(LoginSessionRepository.class); AuthService a = auth(repo); LoginSession s = mock(LoginSession.class); when(repo.findForLogoutByRefreshTokenHash(any())).thenReturn(Optional.of(s));
        a.logout("refresh", null); verify(s).revoke();
    }
    @Test void logoutFallsBackToAuthorizationHeaderSid() {
        LoginSessionRepository repo = mock(LoginSessionRepository.class); JwtTokenProvider jwt = mock(JwtTokenProvider.class); HashIdsUtils ids = mock(HashIdsUtils.class); Claims claims = mock(Claims.class);
        UUID sid = UUID.randomUUID(); LoginSession session = mock(LoginSession.class); Users user = mock(Users.class); when(user.getId()).thenReturn(7L); when(session.getUser()).thenReturn(user);
        when(jwt.parseClaims("access-jwt")).thenReturn(claims); when(claims.get("type", String.class)).thenReturn("access"); when(claims.get("sid", String.class)).thenReturn(sid.toString()); when(claims.getSubject()).thenReturn("encoded"); when(ids.decode("encoded")).thenReturn(7L); when(repo.findById(sid)).thenReturn(Optional.of(session));
        AuthService a = new AuthService(mock(KakaoProperties.class), mock(AppleTokenVerifier.class), mock(AppleOAuthClient.class), mock(AppleCredentialService.class), mock(jakarta.persistence.EntityManager.class), mock(UsersRepository.class), mock(UserPreferencesRepository.class), mock(CertificationRepository.class), jwt, ids, repo, mock(UserDetailsRepository.class), mock(RestTemplate.class));
        a.logout(null, "Bearer access-jwt"); verify(ids).decode("encoded"); verify(session).revoke();
    }
    @Test void expiredRefreshRevokesAndAnnotationAllowsCommit() throws Exception {
        var m = AuthService.class.getMethod("refreshAccessToken", String.class); assertThat(m.getAnnotation(Transactional.class).noRollbackFor()).contains(BusinessException.class);
        LoginSessionRepository repo = mock(LoginSessionRepository.class); LoginSession s = new LoginSession(mock(Users.class), "x", LocalDateTime.now().minusDays(1)); when(repo.findByRefreshTokenHash(any())).thenReturn(Optional.of(s));
        AuthService a = auth(repo);
        assertThatThrownBy(() -> a.refreshAccessToken("expired")).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_REFRESH_TOKEN));
        assertThat(s.getRevokedAt()).isNotNull();
    }
    private AuthService auth(LoginSessionRepository sessions) {
        return new AuthService(mock(KakaoProperties.class), mock(AppleTokenVerifier.class), mock(AppleOAuthClient.class), mock(AppleCredentialService.class), mock(jakarta.persistence.EntityManager.class), mock(UsersRepository.class), mock(UserPreferencesRepository.class), mock(CertificationRepository.class), mock(JwtTokenProvider.class), mock(HashIdsUtils.class), sessions, mock(UserDetailsRepository.class), mock(RestTemplate.class));
    }
}
