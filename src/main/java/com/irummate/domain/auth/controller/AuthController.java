package com.irummate.domain.auth.controller;

import com.irummate.global.logging.RequestLog;
import com.irummate.domain.auth.dto.AppleLoginRequestDto;
import com.irummate.domain.auth.dto.AuthStatusResponseDto;
import com.irummate.domain.auth.dto.LoginResponseDto;
import com.irummate.domain.auth.dto.RefreshTokenResponseDto;
import com.irummate.domain.auth.dto.ReviewLoginRequestDto;
import com.irummate.domain.auth.dto.SignupRequestDto;
import com.irummate.domain.auth.service.AppleNonceService;
import com.irummate.domain.auth.service.AuthService;
import com.irummate.domain.auth.service.ReviewLoginCredentials;
import com.irummate.domain.auth.service.SignupService;
import com.irummate.global.config.OriginProperties;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.JwtProperties;
import com.irummate.global.response.GlobalApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final SignupService signups;
    private final AppleNonceService appleNonceService;
    private final JwtProperties jwtProperties;
    private final OriginProperties origins;
    private final ReviewLoginCredentials reviewLoginCredentials;

    @SecurityRequirements
    @GetMapping("/apple/nonce")
    public GlobalApiResponse<String> appleNonce(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return GlobalApiResponse.success(HttpStatus.OK, "Apple nonce 발급 성공", appleNonceService.issue());
    }

    private static final String LOGIN_FLOW = "기존 회원은 LOGIN_SUCCESS와 로그인 세션을 받습니다. "
            + "신규 사용자는 SIGNUP_REQUIRED와 600초 동안 유효한 일회용 signupToken만 받습니다.";

    @SecurityRequirements
    @Operation(summary = "카카오 소셜 인증", description = LOGIN_FLOW)
    @GetMapping("/kakao/callback")
    public ResponseEntity<GlobalApiResponse<LoginResponseDto>> kakaoCallback(
            @RequestParam(value = "code", required = false) String code) {
        if (code == null || code.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "인가 코드가 필요합니다.");
        }
        return loginResponse(authService.loginWithKakao(code));
    }

    @SecurityRequirements
    @Operation(summary = "Apple 소셜 인증", description = LOGIN_FLOW)
    @PostMapping("/apple/login")
    public ResponseEntity<GlobalApiResponse<LoginResponseDto>> appleLogin(
            @Valid @RequestBody AppleLoginRequestDto request) {
        return loginResponse(authService.loginWithApple(request));
    }

    @SecurityRequirements
    @Operation(summary = "스토어 심사 계정 로그인")
    @PostMapping("/review/login")
    public ResponseEntity<GlobalApiResponse<LoginResponseDto>> reviewLogin(
            @Valid @RequestBody ReviewLoginRequestDto request, HttpServletRequest servletRequest) {
        validateOrigin(servletRequest);
        return loginResponse(authService.loginWithReview(
                reviewLoginCredentials.verify(request.email(), request.password())));
    }

    @SecurityRequirements
    @Operation(summary = "신규 회원 가입 및 로그인",
            description = "소셜 인증에서 받은 가입 토큰, 만 14세 이상 확인(1.0), 이용약관과 기본정보 수집 동의(각 2.0)를 제출합니다.")
    @PostMapping("/signup")
    public ResponseEntity<GlobalApiResponse<LoginResponseDto>> signup(@Valid @RequestBody SignupRequestDto request) {
        return loginResponse(authService.signup(request));
    }

    @SecurityRequirements
    @Operation(summary = "가입 취소 및 임시 토큰 무효화")
    @PostMapping("/signup/cancel")
    public ResponseEntity<Void> cancelSignup(@Valid @RequestBody SignupRequestDto.Cancel request) {
        signups.cancel(request.signupToken());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<GlobalApiResponse<LoginResponseDto>> loginResponse(AuthService.LoginResult result) {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        RequestLog.loginResult(result.response().getStatus());
        boolean loggedIn = result.response().getStatus() == LoginResponseDto.Status.LOGIN_SUCCESS;
        if (loggedIn) {
            response.header(HttpHeaders.SET_COOKIE, createRefreshCookie(result.refreshToken()).toString());
        }
        return response.body(GlobalApiResponse.success(HttpStatus.OK,
                loggedIn ? "로그인 성공" : "회원가입이 필요합니다.", result.response()));
    }

    /**
     * [POST] /api/auth/refresh
     * 역할: 로그인의 유효기간(Access Token 만료)이 다 되었을 때, 브라우저 쿠키에 숨겨둔
     * Refresh Token을 꺼내어 검증한 뒤 새로운 Access Token을 갱신(재발급)해 줍니다.
     */
    @PostMapping("/refresh")
    public ResponseEntity<GlobalApiResponse<RefreshTokenResponseDto>> refresh(
            HttpServletRequest request,
            HttpServletResponse servletResponse
    ) {
        validateOrigin(request);
        String refreshToken = extractRefreshToken(request);
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "Refresh Token이 필요합니다.");
        }

        AuthService.RefreshResult result = authService.refreshAccessToken(refreshToken);
        servletResponse.addHeader("Set-Cookie", createRefreshCookie(result.refreshToken()).toString());

        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK, "Access Token 재발급 성공", result.response()));
    }

    @PostMapping("/logout")
    public ResponseEntity<GlobalApiResponse<Void>> logout(
            HttpServletRequest request,
            HttpServletResponse response,
            @RequestParam(required = false) String scope) {
        validateOrigin(request);
        if ("token".equals(scope)) {
            authService.logout(null, request.getHeader(HttpHeaders.AUTHORIZATION));
            return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK, "로그아웃되었습니다.", null));
        }
        if (scope != null && !scope.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "지원하지 않는 로그아웃 범위입니다.");
        }
        authService.logout(extractRefreshToken(request), request.getHeader(HttpHeaders.AUTHORIZATION));
        // 똑같은 이름의 쿠키를 만들되, 만료시간(maxAge)을 0으로 주어 브라우저가 즉시 삭제하게 만듭니다.
        ResponseCookie clearCookie = ResponseCookie.from("refreshToken", "")
                .httpOnly(true)
                .secure(true)
                .path("/")
                .maxAge(0) // 즉시 만료
                .sameSite("Lax")
                .build();

        response.addHeader("Set-Cookie", clearCookie.toString());
        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK,"로그아웃되었습니다.", null));
    }

    @GetMapping("/status")
    public ResponseEntity<GlobalApiResponse<AuthStatusResponseDto>> status() {
        AuthStatusResponseDto response = authService.getCurrentUserStatus();
        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK,"유저 정보 반환 성공", response));
    }

    //사용자의 HTTP 요청 속 refresh토큰만 추출
    private String extractRefreshToken(HttpServletRequest request) {
        return extractCookie(request, "refreshToken");
    }

    private String extractCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }

        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue(); // 찾았다면 토큰 문자열 반환
            }
        }

        return null;
    }

    private ResponseCookie createRefreshCookie(String token) {
        return ResponseCookie.from("refreshToken", token)
                .httpOnly(true)
                .secure(true)
                .path("/")
                .maxAge(Duration.ofMillis(jwtProperties.getRefreshTokenExpiration()))
                .sameSite("Lax")
                .build();
    }

    private void validateOrigin(HttpServletRequest request) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin != null && !origins.allowedOrigins().contains(origin)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "허용되지 않은 요청 출처입니다.");
        }
    }
}
