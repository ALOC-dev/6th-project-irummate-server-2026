package com.irummate.domain.auth.service;

import com.irummate.domain.auth.dto.AppleLoginRequestDto;
import com.irummate.domain.auth.dto.AuthStatusResponseDto;
import com.irummate.domain.auth.dto.KakaoTokenResponseDto;
import com.irummate.domain.auth.dto.KakaoUserInfoResponseDto;
import com.irummate.domain.auth.dto.LoginResponseDto;
import com.irummate.domain.auth.dto.RefreshTokenResponseDto;
import com.irummate.domain.auth.entity.LoginSession;
import com.irummate.domain.auth.repository.LoginSessionRepository;
import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.user.entity.AuthProvider;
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
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthService {

    private final KakaoProperties kakaoProperties;
    private final AppleTokenVerifier appleTokenVerifier;
    private final AppleOAuthClient appleOAuthClient;
    private final AppleCredentialService appleCredentialService;
    private final EntityManager entityManager;
    private final UsersRepository usersRepository;
    private final UserPreferencesRepository userPreferencesRepository;
    private final CertificationRepository certificationRepository;
    private final JwtTokenProvider jwtTokenProvider;
    private final HashIdsUtils hashIdsUtils;
    private final LoginSessionRepository loginSessionRepository;
    private final UserDetailsRepository userDetailsRepository;

    private final SecureRandom secureRandom = new SecureRandom();

    private final RestTemplate kakaoRestTemplate;

    @Transactional
    public LoginResult loginOrRegister(String code, Boolean ageConfirmed, String ageDocumentVersion) {
        requireAge(ageConfirmed, ageDocumentVersion);
        KakaoTokenResponseDto tokenResponse = getKakaoToken(code);
        KakaoUserInfoResponseDto userInfo = getKakaoUserInfo(tokenResponse.getAccessToken());

        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(hashtextextended(:identity, 0))")
                .setParameter("identity", "KAKAO:" + userInfo.getId()).getSingleResult();
        UserRegistration userRegistration = findOrCreateUser(userInfo);
        usersRepository.findByIdForUpdate(userRegistration.user().getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        return issueLoginResult(userRegistration);
    }

    @Transactional
    public LoginResult loginOrRegisterWithApple(AppleLoginRequestDto request) {
        requireAge(request.getAgeConfirmed(), request.getAgeDocumentVersion());
        AppleTokenVerifier.AppleClaims claims = appleTokenVerifier.verify(request.getIdentityToken(), request.getNonce());
        var tokens = appleOAuthClient.exchange(request.getAuthorizationCode());
        var exchangedClaims = appleTokenVerifier.verifyClaims(tokens.identityToken(), request.getNonce());
        if (!claims.sub().equals(exchangedClaims.sub())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        // Serialize initial registration for the same Apple identity across server instances.
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(hashtextextended(:identity, 0))")
                .setParameter("identity", "APPLE:" + claims.sub()).getSingleResult();
        UserRegistration userRegistration = findOrCreateAppleUser(claims, request);
        usersRepository.findByIdForUpdate(userRegistration.user().getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        validateAccountUsable(userRegistration.user());
        appleCredentialService.store(userRegistration.user().getId(), tokens.refreshToken());
        return issueLoginResult(userRegistration);
    }

    private void requireAge(Boolean confirmed, String version) {
        if (!Boolean.TRUE.equals(confirmed)) throw new BusinessException(ErrorCode.AGE_CONFIRMATION_REQUIRED);
        if (!"1.0".equals(version)) throw new BusinessException(ErrorCode.CONSENT_VERSION_CONFLICT);
    }

    private LoginResult issueLoginResult(UserRegistration userRegistration) {
        Users user = userRegistration.user();
        user.confirmAge();
        validateAccountUsable(user);
        Long internalUserId = user.getId();
        String encodedUserId = hashIdsUtils.encode(internalUserId);

        String refreshToken = generateRefreshToken();
        LoginSession loginSession = loginSessionRepository.save(new LoginSession(
                user,
                hashRefreshToken(refreshToken),
                refreshExpiresAt()
        ));
        String accessToken = jwtTokenProvider.createAccessToken(
                encodedUserId,
                user.getRole().name(),
                loginSession.getId().toString()
        );

        LoginResponseDto response = LoginResponseDto.builder()
                .accessToken(accessToken)
                .isNewUser(userRegistration.isNewUser())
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
        LoginSession session = loginSessionRepository.findByRefreshTokenHash(hashRefreshToken(refreshToken))
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN));

        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        if (!session.isAvailable(now)) {
            session.revoke();
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        Users user = session.getUser();
        validateAccountUsable(user);

        String newRefreshToken = generateRefreshToken();
        session.rotate(hashRefreshToken(newRefreshToken), refreshExpiresAt());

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
            var found = loginSessionRepository.findForLogoutByRefreshTokenHash(hashRefreshToken(refreshToken));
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

    private UserRegistration findOrCreateUser(KakaoUserInfoResponseDto userInfo) {
        String oauthId = userInfo.getId().toString();

        Optional<Users> existingUser = usersRepository.findByProviderAndOauthId(AuthProvider.KAKAO, oauthId);
        if (existingUser.isPresent()) {
            return new UserRegistration(existingUser.get(), false);
        }

        Users newUser = Users.builder()
                .provider(AuthProvider.KAKAO)
                .oauthId(oauthId)
                .email(userInfo.getKakaoAccount() == null ? null : userInfo.getKakaoAccount().getEmail())
                .nickname(null)
                .profileImageUrl(null)
                .build();

        return new UserRegistration(usersRepository.save(newUser), true);
    }

    private UserRegistration findOrCreateAppleUser(AppleTokenVerifier.AppleClaims claims, AppleLoginRequestDto request) {
        Optional<Users> existingUser = usersRepository.findByProviderAndOauthId(AuthProvider.APPLE, claims.sub());
        if (existingUser.isPresent()) {
            return new UserRegistration(existingUser.get(), false);
        }

        String email = claims.email();
        Users newUser = Users.builder()
                .provider(AuthProvider.APPLE)
                .oauthId(claims.sub())
                .email(email)
                .nickname(null)
                .profileImageUrl(null)
                .build();

        return new UserRegistration(usersRepository.save(newUser), true);
    }

    private void validateAccountUsable(Users user) {
        if (user.getStatus() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }
        if (user.getStatus() == UserStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
        }
    }

    private String generateRefreshToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String hashRefreshToken(String refreshToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(refreshToken.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", e);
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
            KakaoTokenResponseDto response = kakaoRestTemplate.postForObject(tokenUri, request, KakaoTokenResponseDto.class);
            if (response == null || response.getAccessToken() == null) {
                throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
            }
            return response;
        } catch (HttpClientErrorException.BadRequest e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        } catch (RestClientException e) {
            throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
        }
    }

    private KakaoUserInfoResponseDto getKakaoUserInfo(String accessToken) {
        String userInfoUri = "https://kapi.kakao.com/v2/user/me";

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);

        HttpEntity<?> request = new HttpEntity<>(headers);

        try {
            KakaoUserInfoResponseDto response = kakaoRestTemplate.exchange(
                    userInfoUri,
                    HttpMethod.GET,
                    request,
                    KakaoUserInfoResponseDto.class
            ).getBody();

            if (response == null || response.getId() == null) {
                throw new BusinessException(ErrorCode.KAKAO_API_ERROR);
            }
            return response;
        } catch (RestClientException e) {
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

    private record UserRegistration(Users user, boolean isNewUser) {
    }
}
