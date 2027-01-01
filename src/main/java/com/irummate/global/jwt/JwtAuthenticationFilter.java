package com.irummate.global.jwt;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.security.AccessTokenAuthenticationService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final AccessTokenAuthenticationService accessTokenAuthenticationService;
    private final SecurityErrorResponseWriter errorWriter;

    public JwtAuthenticationFilter(AccessTokenAuthenticationService accessTokenAuthenticationService,
                                   SecurityErrorResponseWriter errorWriter) {
        this.accessTokenAuthenticationService = accessTokenAuthenticationService;
        this.errorWriter = errorWriter;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String token = resolveToken(request);

        if (token != null) {
            try {
                var auth = accessTokenAuthenticationService.authenticate(token);
                if (auth.role() == UserRole.USER && auth.onboardingStage() == OnboardingStage.AGE_CONFIRMATION
                        && requiresAgeConfirmation(request)) {
                    errorWriter.write(response, ErrorCode.AGE_CONFIRMATION_REQUIRED);
                    return;
                }
                var authentication = new UsernamePasswordAuthenticationToken(
                        auth.userId(), null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + auth.role().name())));
                authentication.setDetails(auth.onboardingStage());
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (BusinessException e) {
                SecurityContextHolder.clearContext();
            } catch (CannotCreateTransactionException | DataAccessResourceFailureException
                     | TransientDataAccessResourceException | QueryTimeoutException e) {
                SecurityContextHolder.clearContext();
                log.warn("Database unavailable during authentication: {}", e.getClass().getSimpleName());
                response.setHeader(HttpHeaders.RETRY_AFTER, "2");
                errorWriter.write(response, ErrorCode.DATABASE_BUSY);
                return;
            } catch (RuntimeException e) {
                SecurityContextHolder.clearContext();
                log.error("Unexpected error during authentication", e);
                errorWriter.write(response, ErrorCode.INTERNAL_ERROR);
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    // 프로필 수정 등 전체 온보딩이 필요 없는 API도 연령 확인 전에는 제한한다.
    private boolean requiresAgeConfirmation(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith("/api/") || path.startsWith("/api/auth/")) return false;
        return switch (request.getMethod()) {
            case "GET" -> !path.equals("/api/notices") && !path.equals("/api/privacy/consents/me");
            case "PUT" -> !path.equals("/api/users/me/age-confirmation");
            case "DELETE" -> !path.equals("/api/users/me") && !path.startsWith("/api/push-tokens/");
            default -> true;
        };
    }

    private String resolveToken(HttpServletRequest request) {
        String authorization = request.getHeader(AUTHORIZATION_HEADER);

        if (authorization != null && authorization.startsWith(BEARER_PREFIX)) {
            return authorization.substring(BEARER_PREFIX.length());
        }

        return null;
    }
}
