package com.irummate.domain.auth.service;

import com.irummate.global.logging.ProviderFailure;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.irummate.global.config.AppleProperties;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import io.jsonwebtoken.Jwts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

@Slf4j
@Component
@RequiredArgsConstructor
public class AppleOAuthClient {
    private final AppleProperties properties;
    private final RestTemplate rest = createRestTemplate();

    private static RestTemplate createRestTemplate() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        return new RestTemplate(factory);
    }

    public TokenResponse exchange(String code) {
        var form = form(properties.getClientId());
        form.add("code", code);
        form.add("grant_type", "authorization_code");
        if (properties.getRedirectUri() != null && !properties.getRedirectUri().isBlank()) {
            form.add("redirect_uri", properties.getRedirectUri());
        }
        try {
            var response = rest.postForEntity("https://appleid.apple.com/auth/token", request(form), TokenResponse.class);
            var result = response.getBody();
            if (result == null || result.identityToken() == null || result.refreshToken() == null
                    || result.refreshToken().isBlank()) {
                ProviderFailure.invalidBody(response.getStatusCode().value());
                throw new BusinessException(ErrorCode.UNAUTHORIZED);
            }
            return result;
        } catch (HttpClientErrorException e) {
            ProviderFailure.record(e);
            log.warn("Apple token exchange failed: status={}", e.getStatusCode());
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "Apple 인가 코드가 유효하지 않습니다.");
        } catch (RestClientException e) {
            ProviderFailure.record(e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "Apple 인증 서버에 연결할 수 없습니다.");
        }
    }

    public void revoke(String clientId, String refreshToken) {
        var form = form(clientId);
        form.add("token", refreshToken);
        form.add("token_type_hint", "refresh_token");
        rest.postForEntity("https://appleid.apple.com/auth/revoke", request(form), Void.class);
    }

    private LinkedMultiValueMap<String, String> form(String clientId) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret(clientId));
        return form;
    }

    private HttpEntity<?> request(LinkedMultiValueMap<String, String> form) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        return new HttpEntity<>(form, headers);
    }

    private String clientSecret(String clientId) {
        try {
            String pem = properties.getPrivateKey().replace("\\n", "\n")
                    .replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            var key = (ECPrivateKey) KeyFactory.getInstance("EC")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            Instant now = Instant.now();
            return Jwts.builder().header().keyId(properties.getKeyId()).and()
                    .issuer(properties.getTeamId()).subject(clientId).audience().single("https://appleid.apple.com")
                    .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(300)))
                    .signWith(key, Jwts.SIG.ES256).compact();
        } catch (Exception e) {
            throw new IllegalStateException("Apple client secret configuration is invalid");
        }
    }

    public record TokenResponse(@JsonProperty("id_token") String identityToken,
                                @JsonProperty("refresh_token") String refreshToken) {}
}
