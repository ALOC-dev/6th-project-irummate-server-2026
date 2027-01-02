package com.irummate.domain.auth.service;

import com.irummate.global.logging.ProviderFailure;
import com.irummate.global.logging.RequestLog;
import com.irummate.domain.auth.dto.AppleLoginRequestDto;
import com.irummate.domain.auth.dto.AuthStatusResponseDto;
import com.irummate.domain.auth.dto.KakaoTokenResponseDto;
import com.irummate.domain.auth.dto.KakaoUserInfoResponseDto;
import com.irummate.domain.auth.dto.LoginResponseDto;
import com.irummate.domain.auth.dto.RefreshTokenResponseDto;
import com.irummate.domain.auth.dto.SignupRequestDto;
import com.irummate.domain.auth.entity.LoginSession;
import com.irummate.domain.auth.entity.PendingSignup;
import com.irummate.domain.auth.repository.LoginSessionRepository;
import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.user.entity.AuthProvider;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.config.KakaoProperties;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthService {

    private final KakaoProperties kakaoProperties;
    private final AppleTokenVerifier appleTokenVerifier;
    private final AppleOAuthClient appleOAuthClient;
    private final AppleCredentialService appleCredentialService;
    private final SignupService signups;
    private final UsersRepository usersRepository;
    private final UserPreferencesRepository userPreferencesRepository;
    private final CertificationRepository certificationRepository;
    private final JwtTokenProvider jwtTokenProvider;
    private final HashIdsUtils hashIdsUtils;
    private final LoginSessionRepository loginSessionRepository;
    private final UserDetailsRepository userDetailsRepository;

    private final RestTemplate kakaoRestTemplate;

    @Transactional
    public LoginResult loginWithKakao(String code) {
        RequestLog.stage("KAKAO", "TOKEN");
        KakaoTokenResponseDto tokenResponse = getKakaoToken(code);
        RequestLog.stage("KAKAO", "USER_INFO");
        KakaoUserInfoResponseDto info = getKakaoUserInfo(tokenResponse.getAccessToken());
        RequestLog.stage("KAKAO", "SESSION");
        var signup = signups.lockForLogin(AuthProvider.KAKAO, info.getId().toString());
        String email = info.getKakaoAccount() == null ? null : info.getKakaoAccount().getEmail();
        return loginOrRequestSignup(signup, email, null);
    }

    @Transactional
    public LoginResult loginWithApple(AppleLoginRequestDto request) {
        RequestLog.stage("APPLE", "VERIFY");
        var claims = appleTokenVerifier.verify(request.getIdentityToken(), request.getNonce());
        // 취소·만료에 따른 기존 연결 해제와 새 인가 코드 교환이 겹치지 않게 한다.
        RequestLog.stage("APPLE", "SESSION");
        var signup = signups.lockForLogin(AuthProvider.APPLE, claims.sub());
        RequestLog.stage("APPLE", "TOKEN");
        var tokens = appleOAuthClient.exchange(request.getAuthorizationCode());
        RequestLog.stage("APPLE", "VERIFY_EXCHANGE");
        var exchanged = appleTokenVerifier.verifyClaims(tokens.identityToken(), request.getNonce());
        if (!claims.sub().equals(exchanged.sub())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return loginOrRequestSignup(signup, claims.email() != null ? claims.email() : exchanged.email(),
                tokens.refreshToken());
    }

    private LoginResult loginOrRequestSignup(PendingSignup signup, String email, String appleRefreshToken) {
        RequestLog.stage(signup.getProvider().name(), "SESSION");
        var account = usersRepository.findByProviderAndOauthId(signup.getProvider(), signup.getOauthId());
        if (account.isEmpty()) {
            RequestLog.stage(signup.getProvider().name(), "SIGNUP");
            String token = signups.issue(signup, email, appleRefreshToken);
            return new LoginResult(LoginResponseDto.builder()
                    .status(LoginResponseDto.Status.SIGNUP_REQUIRED)
                    .signupToken(token).expiresIn(PendingSignup.TTL_SECONDS).build(), null);
        }

        Users user = account.get();
        validateAccountUsable(user);
        if (user.getProvider() == AuthProvider.APPLE) {
            appleCredentialService.store(user.getId(), appleRefreshToken);
        }
        return issueLoginResult(user, false);
    }

    @Transactional
    public LoginResult loginWithReview(String identity) {
        RequestLog.stage("REVIEW", "SESSION");
        Users user = usersRepository.findByProviderAndOauthId(AuthProvider.REVIEW, identity)
                .filter(account -> account.getStatus() == UserStatus.ACTIVE && account.getRole() == UserRole.USER)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        return issueLoginResult(user, false);
    }

    @Transactional
    public LoginResult signup(SignupRequestDto request) {
        return issueLoginResult(signups.complete(request), true);
    }

    private LoginResult issueLoginResult(Users user, boolean newUser) {
        Long internalUserId = user.getId();
        String encodedUserId = hashIdsUtils.encode(internalUserId);

        String refreshToken = OpaqueTokens.generate();
        LoginSession loginSession = loginSessionRepository.save(new LoginSession(
                user,
                OpaqueTokens.hash(refreshToken),
                refreshExpiresAt()
        ));
        String accessToken = jwtTokenProvider.createAccessToken(
                encodedUserId,
                user.getRole().name(),
                loginSession.getId().toString()
        );

        LoginResponseDto response = LoginResponseDto.builder()
                .accessToken(accessToken)
                .status(LoginResponseDto.Status.LOGIN_SUCCESS)
                .isNewUser(newUser)
                .tokenType("Bearer")
                .accessTokenExpiresIn(jwtTokenProvider.getAccessTokenExpiration() / 1000)
                .user(LoginResponseDto.UserInfo.builder()
                        .id(encodedUserId)
                        .nickname(user.getNickname())
                        .role(user.getRole().name())
                        .status(user.getStatus().name())
                        .build())
                .build();

        return new LoginResult(response, refreshToken);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public RefreshResult refreshAccessToken(String refreshToken) {
        LoginSession session = loginSessionRepository.findByRefreshTokenHash(OpaqueTokens.hash(refreshToken))
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN));

        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        if (!session.isAvailable(now)) {
            session.revoke();
            RequestLog.revoked(1);
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        Users user = session.getUser();
        validateAccountUsable(user);

        String newRefreshToken = OpaqueTokens.generate();
        session.rotate(OpaqueTokens.hash(newRefreshToken), refreshExpiresAt());

        String accessToken = jwtTokenProvider.createAccessToken(
                hashIdsUtils.encode(user.getId()),
                user.getRole().name(),
                session.getId().toString()
        );

        RefreshTokenResponseDto response = RefreshTokenResponseDto.builder()
                .accessToken(accessToken)
                .tokenType("Bearer")
                .accessTokenExpiresIn(jwtTokenProvider.getAccessTokenExpiration() / 1000)
                .build();

        return new RefreshResult(response, newRefreshToken);
    }

    @Transactional
    public void logout(String refreshToken, String authorizationHeader) {
        boolean revoked = false;
        if (refreshToken != null && !refreshToken.isBlank()) {
            var found = loginSessionRepository.findForLogoutByRefreshTokenHash(OpaqueTokens.hash(refreshToken));
            if (found.isPresent()) { found.get().revoke(); revoked = true; }
        }
        if (!revoked && authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            try {
                var claims = jwtTokenProvider.parseClaims(authorizationHeader.substring(7));
                if (!"access".equals(claims.get("type", String.class))) return;
                UUID sessionId = UUID.fromString(claims.get("sid", String.class));
                Long userId = hashIdsUtils.decode(claims.getSubject());
                loginSessionRepository.findById(sessionId)
                        .filter(s -> s.getUser().getId().equals(userId)).ifPresent(LoginSession::revoke);
            } catch (Exception ignored) { }
        }
    }

    public void logout(String refreshToken) { logout(refreshToken, null); }

    public AuthStatusResponseDto getCurrentUserStatus() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() == null
                || "anonymousUser".equals(authentication.getPrincipal())) {
            return AuthStatusResponseDto.builder().authenticated(false).build();
        }

        String userId = authentication.getPrincipal().toString();
        Users user;
        try {
            user = usersRepository.findById(Long.valueOf(userId)).orElse(null);
        } catch (NumberFormatException e) {
            return AuthStatusResponseDto.builder().authenticated(false).build();
        }

        if (user == null) {
            return AuthStatusResponseDto.builder().authenticated(false).build();
        }

        if (user.getStatus() == UserStatus.WITHDRAWN) {
            return AuthStatusResponseDto.builder().authenticated(false).build();
        }

        // 로그인 상태에도 현재 학기의 인증 상태만 반영
        Certification currentCertification = certificationRepository
                .findByUser_IdAndSemester(user.getId(), SemesterUtils.currentSemester())
                .orElse(null);

        return AuthStatusResponseDto.builder()
                .authenticated(true)
                .user(AuthStatusResponseDto.UserInfo.builder()
                        .id(hashIdsUtils.encode(user.getId()))
                        .nickname(user.getNickname())
                .onboardingStage(authentication.getDetails() instanceof com.irummate.domain.auth.entity.OnboardingStage stage
                        ? stage.name() : null)
                        .role(user.getRole().name())
                        .status(user.getStatus().name())
                        .certificationStatus(
                                currentCertificationStatus(currentCertification)
                        )
                        .detailsCompleted(userDetailsRepository.existsById(user.getId()))
                        .surveyCompleted(isSurveyCompleted(userId))
                        .build())
                .build();
    }

    private void validateAccountUsable(Users user) {
        if (user.getStatus() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
    }

    private LocalDateTime refreshExpiresAt() {
        return LocalDateTime.now(ZoneId.of("Asia/Seoul"))
                .plusNanos(jwtTokenProvider.getRefreshTokenExpiration() * 1_000_000);
    }

    private KakaoTokenResponseDto getKakaoToken(String code) {
        String tokenUri = "https://kauth.kakao.com/oauth/token";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("grant_type", "authorization_code");
        params.add("client_id", kakaoProperties.getClientId());
        params.add("client_secret", kakaoProperties.getClientSecret());
        params.add("redirect_uri", kakaoProperties.getRedirectUri());
        params.add("code", code);

        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(params, headers);

        try {
            var entity = kakaoRestTemplate.postForEntity(tokenUri, request, KakaoTokenResponseDto.class);
            var response = entity.getBody();
            if (response == null || response.getAccessToken() == null || response.getAccessToken().isBlank()) {
                ProviderFailure.invalidBody(entity.getStatusCode().value());
                throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
            }
            return response;
        } catch (HttpClientErrorException.BadRequest e) {
            ProviderFailure.record(e);
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        } catch (RestClientException e) {
            ProviderFailure.record(e);
            throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
        }
    }

    private KakaoUserInfoResponseDto getKakaoUserInfo(String accessToken) {
        String userInfoUri = "https://kapi.kakao.com/v2/user/me";

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);

        HttpEntity<?> request = new HttpEntity<>(headers);

        try {
            var entity = kakaoRestTemplate.exchange(
                    userInfoUri,
                    HttpMethod.GET,
                    request,
                    KakaoUserInfoResponseDto.class
            );
            var response = entity.getBody();
            if (response == null || response.getId() == null) {
                ProviderFailure.invalidBody(entity.getStatusCode().value());
                throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
            }
            return response;
        } catch (RestClientException e) {
            ProviderFailure.record(e);
            throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
        }
    }

    private boolean isSurveyCompleted(String userId) {
        return userPreferencesRepository.findByUserId(Long.valueOf(userId))
                .map(userPreferences -> Boolean.TRUE.equals(userPreferences.getIsCompleted()))
                .orElse(false);
    }

    private String currentCertificationStatus(Certification certification) {
        if (certification == null) {
            return "NONE";
        }
        if (certification.getCertificationStatus() == com.irummate.domain.certification.entity.CertificationStatus.APPROVED
                && certification.getExpiresAt() != null
                && !certification.getExpiresAt().isAfter(LocalDateTime.now(ZoneId.of("Asia/Seoul")))) {
            return com.irummate.domain.certification.entity.CertificationStatus.EXPIRED.name();
        }
        return certification.getCertificationStatus().name();
    }

    public record LoginResult(LoginResponseDto response, String refreshToken) {
    }

    public record RefreshResult(RefreshTokenResponseDto response, String refreshToken) {
    }
}
