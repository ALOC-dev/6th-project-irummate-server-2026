package com.irummate.domain.auth.service;

import com.irummate.global.logging.RequestLog;
import com.irummate.global.config.AppleProperties;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class AppleTokenVerifier {

    private static final String APPLE_JWKS_URL = "https://appleid.apple.com/auth/keys";
    private static final String APPLE_ISSUER = "https://appleid.apple.com";

    private final AppleProperties appleProperties;
    private final AppleNonceService nonceService;
    private volatile JwtDecoder jwtDecoder;

    public AppleClaims verify(String identityToken, String expectedNonce) {
        AppleClaims claims = verifyClaims(identityToken, expectedNonce);
        nonceService.consume(expectedNonce);
        return claims;
    }

    public AppleClaims verifyClaims(String identityToken, String expectedNonce) {
        if (appleProperties.getClientId() == null || appleProperties.getClientId().isBlank()) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "Apple Client ID가 설정되지 않았습니다.");
        }

        try {
            Jwt jwt = getJwtDecoder().decode(identityToken);
            String subject = jwt.getSubject();
            if (subject == null || subject.isBlank()) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "유효하지 않은 Apple identityToken입니다.");
            }
            if (expectedNonce == null || !expectedNonce.equals(jwt.getClaimAsString("nonce"))) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "Apple nonce가 일치하지 않습니다.");
            }
            String email = jwt.getClaimAsString("email");
            return new AppleClaims(subject, email);
        } catch (JwtException e) {
            RequestLog.exception(e);
            log.warn("Apple identityToken 검증 실패: {}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "유효하지 않은 Apple identityToken입니다.");
        }
    }

    private JwtDecoder getJwtDecoder() {
        if (jwtDecoder == null) {
            synchronized (this) {
                if (jwtDecoder == null) {
                    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(APPLE_JWKS_URL).build();
                    OAuth2TokenValidator<Jwt> issuerValidator = JwtValidators.createDefaultWithIssuer(APPLE_ISSUER);
                    OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<List<String>>(
                            "aud",
                            aud -> aud != null && aud.contains(appleProperties.getClientId())
                    );
                    decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(issuerValidator, audienceValidator));
                    jwtDecoder = decoder;
                }
            }
        }
        return jwtDecoder;
    }

    public record AppleClaims(String sub, String email) {
    }
}
