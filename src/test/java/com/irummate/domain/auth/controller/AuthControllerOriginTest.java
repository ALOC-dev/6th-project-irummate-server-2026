package com.irummate.domain.auth.controller;

import com.irummate.domain.auth.dto.RefreshTokenResponseDto;
import com.irummate.domain.auth.service.*;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.jwt.*;
import com.irummate.global.security.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AuthController.class, properties = "spring.config.import=")
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class})
class AuthControllerOriginTest {
    @Autowired MockMvc mvc;
    @MockitoBean AuthService authService;
    @MockitoBean AppleNonceService appleNonceService;
    @MockitoBean JwtProperties jwtProperties;
    @MockitoBean AccessTokenAuthenticationService accessTokens;

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:5173", "https://www.irummate.com", "https://irummate.com", "https://test.irummate.com", "capacitor://localhost", "https://localhost"})
    void trustedOriginsAreAllowed(String origin) throws Exception {
        when(jwtProperties.getRefreshTokenExpiration()).thenReturn(1209600000L);
        when(authService.refreshAccessToken("dummy")).thenReturn(new AuthService.RefreshResult(RefreshTokenResponseDto.builder().accessToken("new-at").tokenType("Bearer").accessTokenExpiresIn(900L).build(), "new-rt"));
        mvc.perform(post("/api/auth/refresh").header(HttpHeaders.ORIGIN, origin).cookie(new jakarta.servlet.http.Cookie("refreshToken", "dummy"))).andExpect(status().isOk());
        mvc.perform(post("/api/auth/logout").header(HttpHeaders.ORIGIN, origin)).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example.com", "http://localhost.com:5173"})
    void untrustedOriginsAreRejected(String origin) throws Exception {
        mvc.perform(post("/api/auth/refresh").header(HttpHeaders.ORIGIN, origin).cookie(new jakarta.servlet.http.Cookie("refreshToken", "dummy"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").header(HttpHeaders.ORIGIN, origin)).andExpect(status().isForbidden());
    }
}
