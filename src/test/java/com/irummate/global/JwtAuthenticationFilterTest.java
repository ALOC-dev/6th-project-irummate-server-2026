package com.irummate.global;

import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JwtAuthenticationFilterTest {
    private final JwtTokenProvider tokens = mock(JwtTokenProvider.class);
    private final HashIdsUtils ids = mock(HashIdsUtils.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, ids, users,
            new SecurityErrorResponseWriter(mapper));
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/me");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final FilterChain chain = mock(FilterChain.class);

    @BeforeEach
    void setUp() {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer access-token");
        Claims claims = mock(Claims.class);
        when(tokens.validateAccessToken("access-token")).thenReturn(true);
        when(tokens.parseClaims("access-token")).thenReturn(claims);
        when(claims.getSubject()).thenReturn("user-id");
        when(claims.get("sid", String.class)).thenReturn("session-id");
        when(ids.decode("user-id")).thenReturn(1L);
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    static Stream<RuntimeException> unavailableDatabase() {
        return Stream.of(new CannotCreateTransactionException("connection pool unavailable"),
                new DataAccessResourceFailureException("connection failed"),
                new TransientDataAccessResourceException("database temporarily unavailable"),
                new QueryTimeoutException("query timed out"));
    }

    @ParameterizedTest
    @MethodSource("unavailableDatabase")
    void databaseFailureReturnsServiceUnavailableInsteadOfUnauthorized(RuntimeException failure) throws Exception {
        when(users.findById(1L)).thenThrow(failure);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        assertThat(mapper.readTree(response.getContentAsString()).get("code").asText()).isEqualTo("DATABASE_BUSY");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(chain);
    }

    @Test
    void invalidTokenSubjectStillReturnsUnauthorized() throws Exception {
        when(ids.decode("user-id")).thenThrow(new BusinessException(ErrorCode.INVALID_INPUT));

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(mapper.readTree(response.getContentAsString()).get("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isNull();
        verifyNoInteractions(users, chain);
    }

    @Test
    void unexpectedLookupErrorReturnsInternalError() throws Exception {
        when(users.findById(1L)).thenThrow(new IllegalStateException("unexpected lookup error"));

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(mapper.readTree(response.getContentAsString()).get("code").asText()).isEqualTo("INTERNAL_ERROR");
        verifyNoInteractions(chain);
    }

    @Test
    void validUserStillAuthenticates() throws Exception {
        mockUser(UserStatus.ACTIVE);

        filter.doFilter(request, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(1L);
        verify(chain).doFilter(request, response);
    }

    @Test
    void bannedUserCanStillWithdraw() throws Exception {
        mockUser(UserStatus.BANNED);
        request.setMethod("DELETE");

        filter.doFilter(request, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(1L);
        verify(chain).doFilter(request, response);
    }

    @Test
    void bannedUserCannotAuthenticateForOrdinaryRequest() throws Exception {
        mockUser(UserStatus.BANNED);

        filter.doFilter(request, response, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(chain).doFilter(request, response);
    }

    private void mockUser(UserStatus status) {
        Users user = mock(Users.class);
        when(user.getStatus()).thenReturn(status);
        when(user.getRole()).thenReturn(UserRole.USER);
        when(users.findById(1L)).thenReturn(Optional.of(user));
    }
}
