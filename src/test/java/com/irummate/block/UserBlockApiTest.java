package com.irummate.block;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.block.controller.UserBlockController;
import com.irummate.domain.block.dto.BlockedUserResponseDto;
import com.irummate.domain.block.dto.UserBlocksResponseDto;
import com.irummate.domain.block.service.UserBlockService;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.AccessTokenAuthenticationService;
import com.irummate.global.util.HashIdsUtils;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import com.irummate.domain.user.entity.UserRole;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(UserBlockController.class)
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class})
class UserBlockApiTest {
    @Autowired MockMvc mvc;
    @MockitoBean UserBlockService service;
    @MockitoBean JwtTokenProvider jwt;
    @MockitoBean HashIdsUtils hashIds;
    @MockitoBean UsersRepository users;
    @MockitoBean AccessTokenAuthenticationService accessTokens;

    @BeforeEach void authentication() {
        Claims claims = mock(Claims.class);
        when(jwt.validateAccessToken("token")).thenReturn(true);
        when(jwt.parseClaims("token")).thenReturn(claims);
        when(claims.getSubject()).thenReturn("me");
        when(claims.get("sid", String.class)).thenReturn("test-session");
        when(hashIds.decode("me")).thenReturn(1L);
        when(hashIds.decode("target")).thenReturn(2L);
        when(users.findById(1L)).thenReturn(Optional.of(Users.builder().oauthId("test").nickname("me").build()));
        when(accessTokens.authenticate("token")).thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(1L, UserRole.USER, UUID.randomUUID(), Instant.now().plusSeconds(60), OnboardingStage.COMPLETE));
    }

    @Test void allEndpointsRequireAuthentication() throws Exception {
        mvc.perform(post("/api/users/target/block")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/users/target/block")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/blocks")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/target/block-status")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test void jwtPrincipalDeterminesBlockerAndUnblockOwner() throws Exception {
        mvc.perform(post("/api/users/target/block").header("Authorization", "Bearer token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));
        mvc.perform(delete("/api/users/target/block").header("Authorization", "Bearer token"))
                .andExpect(status().isOk());
        verify(service).block(1L, 2L);
        verify(service).unblock(1L, 2L);
    }

    @Test void statusOnlyExposesMyDirection() throws Exception {
        when(service.getMyBlockStatus(1L, 2L)).thenReturn(false);
        mvc.perform(get("/api/users/target/block-status").header("Authorization", "Bearer token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.blocked").value(false))
                .andExpect(jsonPath("$.data.blockedByTarget").doesNotExist());
        verify(service).getMyBlockStatus(1L, 2L);
        verify(service, never()).isBlockedBetween(anyLong(), anyLong());
    }

    @Test void listDoesNotExposePersonalDetails() throws Exception {
        when(service.findMyBlocks(1L, 0, 20)).thenReturn(new UserBlocksResponseDto(
                List.of(new BlockedUserResponseDto("target", "닉네임", false, LocalDateTime.now())), 0, 20, 1, 1));
        mvc.perform(get("/api/users/blocks").header("Authorization", "Bearer token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].userId").value("target"))
                .andExpect(jsonPath("$.data.content[0].withdrawn").value(false))
                .andExpect(jsonPath("$.data.content[0].email").doesNotExist())
                .andExpect(jsonPath("$.data.content[0].phoneNumber").doesNotExist());
    }

    @Test void businessErrorsUseGlobalResponse() throws Exception {
        doThrow(new BusinessException(ErrorCode.SELF_BLOCK_NOT_ALLOWED)).when(service).block(1L, 1L);
        mvc.perform(post("/api/users/me/block").header("Authorization", "Bearer token"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SELF_BLOCK_NOT_ALLOWED"));
        doThrow(new BusinessException(ErrorCode.USER_NOT_FOUND)).when(service).block(1L, 2L);
        mvc.perform(post("/api/users/target/block").header("Authorization", "Bearer token"))
                .andExpect(status().isNotFound());
    }

    @Test void malformedPaginationAndHashIdReturn400() throws Exception {
        mvc.perform(get("/api/users/blocks").param("page", "oops").header("Authorization", "Bearer token"))
                .andExpect(status().isBadRequest());
        when(hashIds.decode("invalid")).thenThrow(new BusinessException(ErrorCode.INVALID_INPUT));
        mvc.perform(post("/api/users/invalid/block").header("Authorization", "Bearer token"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
