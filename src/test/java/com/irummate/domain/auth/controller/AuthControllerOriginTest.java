package com.irummate.domain.auth.controller;

import com.irummate.domain.auth.dto.LoginResponseDto;
import com.irummate.domain.auth.dto.RefreshTokenResponseDto;
import com.irummate.domain.auth.service.*;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.jwt.*;
import com.irummate.global.security.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(controllers = AuthController.class, properties = {
        "spring.config.import=",
        "app.security.allowed-origins=https://www.irummate.com,https://irummate.com,capacitor://localhost,https://localhost"
})
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class})
class AuthControllerOriginTest {
    @Autowired MockMvc mvc;
    @MockitoBean AuthService authService;
    @MockitoBean SignupService signupService;
    @MockitoBean ReviewLoginCredentials reviewLoginCredentials;
    @MockitoBean AppleNonceService appleNonceService;
    @MockitoBean JwtProperties jwtProperties;
    @MockitoBean AccessTokenAuthenticationService accessTokens;

    @Test
    void reviewLoginReturnsTheStandardLoginResponseAndRefreshCookie() throws Exception {
        when(jwtProperties.getRefreshTokenExpiration()).thenReturn(1209600000L);
        when(reviewLoginCredentials.verify("irummate.review.a@irummate.com", "test-only-password"))
                .thenReturn("irummate.review.a");
        when(authService.loginWithReview("irummate.review.a")).thenReturn(new AuthService.LoginResult(
                LoginResponseDto.builder().status(LoginResponseDto.Status.LOGIN_SUCCESS).accessToken("new-at").build(),
                "new-rt"));

        mvc.perform(post("/api/auth/review/login")
                        .header(HttpHeaders.ORIGIN, "https://www.irummate.com")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"irummate.review.a@irummate.com","password":"test-only-password"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("LOGIN_SUCCESS"))
                .andExpect(cookie().value("refreshToken", "new-rt"))
                .andExpect(cookie().httpOnly("refreshToken", true))
                .andExpect(cookie().secure("refreshToken", true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://www.irummate.com", "https://irummate.com", "capacitor://localhost", "https://localhost"})
    void trustedOriginsAreAllowed(String origin) throws Exception {
        when(jwtProperties.getRefreshTokenExpiration()).thenReturn(1209600000L);
        when(authService.refreshAccessToken("dummy")).thenReturn(new AuthService.RefreshResult(RefreshTokenResponseDto.builder().accessToken("new-at").tokenType("Bearer").accessTokenExpiresIn(900L).build(), "new-rt"));
        mvc.perform(post("/api/auth/refresh").header(HttpHeaders.ORIGIN, origin).cookie(new jakarta.servlet.http.Cookie("refreshToken", "dummy"))).andExpect(status().isOk());
        mvc.perform(post("/api/auth/logout").header(HttpHeaders.ORIGIN, origin)).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://test.irummate.com", "http://localhost:5173", "https://evil.example.com"})
    void untrustedOriginsAreRejected(String origin) throws Exception {
        mvc.perform(post("/api/auth/refresh").header(HttpHeaders.ORIGIN, origin).cookie(new jakarta.servlet.http.Cookie("refreshToken", "dummy"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").header(HttpHeaders.ORIGIN, origin)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout?scope=token").header(HttpHeaders.ORIGIN, origin)).andExpect(status().isForbidden());
    }

    @Test
    void logoutWithTokenScopeRevokesOnlyAuthorizationSessionAndPreservesCookie() throws Exception {
        when(accessTokens.authenticate("delayed-a-at"))
                .thenThrow(new com.irummate.global.exception.BusinessException(
                        com.irummate.global.exception.ErrorCode.UNAUTHORIZED));
        mvc.perform(post("/api/auth/logout?scope=token")
                        .header(HttpHeaders.ORIGIN, "https://www.irummate.com")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer delayed-a-at")
                        .cookie(new jakarta.servlet.http.Cookie("refreshToken", "active-b-rt")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().doesNotExist(HttpHeaders.SET_COOKIE));
        verify(authService).logout(null, "Bearer delayed-a-at");
    }

    @Test
    void logoutWithTokenScopeWithoutAuthorizationIsIdempotentAndPreservesCookie() throws Exception {
        mvc.perform(post("/api/auth/logout?scope=token")
                        .header(HttpHeaders.ORIGIN, "https://www.irummate.com")
                        .cookie(new jakarta.servlet.http.Cookie("refreshToken", "active-b-rt")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().doesNotExist(HttpHeaders.SET_COOKIE));
        verify(authService).logout(null, null);
    }

    @Test
    void logoutWithInvalidScopeReturnsBadRequest() throws Exception {
        mvc.perform(post("/api/auth/logout?scope=unknown")
                        .header(HttpHeaders.ORIGIN, "https://www.irummate.com"))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void logoutWithoutScopeClearsRefreshCookie() throws Exception {
        mvc.perform(post("/api/auth/logout")
                        .header(HttpHeaders.ORIGIN, "https://www.irummate.com")
                        .cookie(new jakarta.servlet.http.Cookie("refreshToken", "active-b-rt")))
                .andExpect(status().isOk())
                .andExpect(cookie().maxAge("refreshToken", 0));
    }
}
