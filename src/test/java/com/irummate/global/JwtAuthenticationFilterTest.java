package com.irummate.global;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.security.AccessTokenAuthenticationService;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.domain.user.entity.UserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.*;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JwtAuthenticationFilterTest {
    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }
    private JwtAuthenticationFilter filter(AccessTokenAuthenticationService service) {
        return new JwtAuthenticationFilter(service, new SecurityErrorResponseWriter(JsonMapper.builder().build()));
    }
    private MockHttpServletRequest request() { var r = new MockHttpServletRequest(); r.addHeader("Authorization", "Bearer token"); return r; }
    @Test void activeTokenAuthenticates() throws Exception {
        var service = mock(AccessTokenAuthenticationService.class);
        when(service.authenticate("token")).thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(7L, UserRole.USER, UUID.randomUUID(), Instant.now().plusSeconds(60), OnboardingStage.COMPLETE));
        var chain = new MockFilterChain(); filter(service).doFilter(request(), new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(7L);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
        assertThat(chain.getRequest()).isNotNull();
    }
    @Test void businessFailurePassesThrough() throws Exception { assertBusinessFailure("GET", "/api/users/me"); assertBusinessFailure("DELETE", "/api/users/me"); }
    private void assertBusinessFailure(String method, String uri) throws Exception {
        var service = mock(AccessTokenAuthenticationService.class); when(service.authenticate("token")).thenThrow(new BusinessException(ErrorCode.UNAUTHORIZED));
        var req = request(); req.setMethod(method); req.setRequestURI(uri); var response = new MockHttpServletResponse(); var chain = new MockFilterChain();
        filter(service).doFilter(req, response, chain); assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull(); assertThat(chain.getRequest()).isNotNull(); assertThat(response.getContentAsString()).isEmpty();
    }
    static Stream<RuntimeException> dbFailures() { return Stream.of(new CannotCreateTransactionException("x"), new DataAccessResourceFailureException("x"), new TransientDataAccessResourceException("x"), new QueryTimeoutException("x")); }
    @ParameterizedTest @MethodSource("dbFailures") void databaseFailureReturns503(RuntimeException e) throws Exception { var s=mock(AccessTokenAuthenticationService.class); when(s.authenticate("token")).thenThrow(e); var r=new MockHttpServletResponse(); filter(s).doFilter(request(),r,new MockFilterChain()); assertThat(r.getStatus()).isEqualTo(503); assertThat(r.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2"); assertThat(r.getContentAsString()).contains("DATABASE_BUSY"); assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull(); }
    @Test void unexpectedFailureReturns500() throws Exception { var s=mock(AccessTokenAuthenticationService.class); when(s.authenticate("token")).thenThrow(new IllegalStateException()); var r=new MockHttpServletResponse(); var c=new MockFilterChain(); filter(s).doFilter(request(),r,c); assertThat(r.getStatus()).isEqualTo(500); assertThat(r.getContentAsString()).contains("INTERNAL_ERROR"); assertThat(c.getRequest()).isNull(); }
}
