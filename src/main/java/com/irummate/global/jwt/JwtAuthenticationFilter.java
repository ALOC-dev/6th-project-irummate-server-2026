package com.irummate.global.jwt;

import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import io.jsonwebtoken.Claims;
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

    private final JwtTokenProvider jwtTokenProvider;
    private final HashIdsUtils hashIdsUtils;
    private final UsersRepository usersRepository;
    private final SecurityErrorResponseWriter errorWriter;

    public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider,
                                   HashIdsUtils hashIdsUtils,
                                   UsersRepository usersRepository,
                                   SecurityErrorResponseWriter errorWriter) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.hashIdsUtils = hashIdsUtils;
        this.usersRepository = usersRepository;
        this.errorWriter = errorWriter;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String token = resolveToken(request);

        if (token != null && jwtTokenProvider.validateAccessToken(token)) {
            Long userId;
            String sessionId;
            // 토큰 해석 실패와 DB 조회 실패를 분리한다.
            try {
                Claims claims = jwtTokenProvider.parseClaims(token);
                userId = hashIdsUtils.decode(claims.getSubject());
                sessionId = claims.get("sid", String.class);
            } catch (RuntimeException e) {
                SecurityContextHolder.clearContext();
                errorWriter.write(response, ErrorCode.UNAUTHORIZED);
                return;
            }

            try {
                boolean withdrawalRequest = "DELETE".equalsIgnoreCase(request.getMethod())
                        && "/api/users/me".equals(request.getRequestURI());

                usersRepository.findById(userId)
                        .filter(user -> user.getStatus() != UserStatus.WITHDRAWN)
                        .filter(user -> user.getStatus() != UserStatus.BANNED || withdrawalRequest)
                        .filter(user -> sessionId != null && !sessionId.isBlank())
                        .ifPresent(user -> {
                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    userId,
                                    null,
                                    List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()))
                            );

                    SecurityContextHolder.getContext().setAuthentication(authentication);
                });
            } catch (CannotCreateTransactionException | DataAccessResourceFailureException
                     | TransientDataAccessResourceException | QueryTimeoutException e) {
                SecurityContextHolder.clearContext();
                // 인증이 실패한 것이 아니므로 토큰을 갱신하지 않고 잠시 후 재시도하도록 안내한다.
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

    private String resolveToken(HttpServletRequest request) {
        String authorization = request.getHeader(AUTHORIZATION_HEADER);

        if (authorization != null && authorization.startsWith(BEARER_PREFIX)) {
            return authorization.substring(BEARER_PREFIX.length());
        }

        return null;
    }
}
