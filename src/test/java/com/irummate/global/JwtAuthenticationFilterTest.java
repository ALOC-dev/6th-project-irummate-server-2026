package com.irummate.global;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.security.AccessTokenAuthenticationService;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.domain.user.entity.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JwtAuthenticationFilterTest {
    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }
    @Test
    void activeTokenAuthenticatesAndBusinessFailurePassesThrough() throws Exception {
        var access = mock(AccessTokenAuthenticationService.class);
        var writer = mock(SecurityErrorResponseWriter.class);
        var filter = new JwtAuthenticationFilter(access, writer);
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer token");
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        when(access.authenticate("token")).thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(
                7L, UserRole.USER, UUID.randomUUID(), Instant.now().plusSeconds(60)));
        filter.doFilter(request, response, chain);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(7L);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
        reset(access);
        when(access.authenticate("token")).thenThrow(new BusinessException(com.irummate.global.exception.ErrorCode.UNAUTHORIZED));
        var pass = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), pass);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(pass.getRequest()).isNotNull();
        verify(writer, never()).write(any(), any());
        reset(access);
        when(access.authenticate("token")).thenThrow(new RuntimeException("boom"));
        var failed = new MockFilterChain(); var failedResponse = new MockHttpServletResponse();
        filter.doFilter(request, failedResponse, failed);
        assertThat(failed.getRequest()).isNull();
        verify(writer).write(failedResponse, com.irummate.global.exception.ErrorCode.UNAUTHORIZED);
    }
}
