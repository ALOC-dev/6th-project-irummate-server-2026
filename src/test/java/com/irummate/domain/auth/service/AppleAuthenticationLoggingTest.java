package com.irummate.domain.auth.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.irummate.domain.auth.repository.AppleCredentialRepository;
import com.irummate.domain.auth.scheduler.AppleRevocationScheduler;
import com.irummate.global.config.AppleProperties;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class AppleAuthenticationLoggingTest {
    private static final String MARKER = "dummy-sensitive-value";

    @Test
    void tokenExchangeDoesNotLogResponseBody() throws Exception {
        AppleProperties properties = new AppleProperties();
        properties.setClientId("test-client");
        properties.setTeamId("test-team");
        properties.setKeyId("test-key");
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        properties.setPrivateKey(Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded()));
        var client = new AppleOAuthClient(properties);
        var server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(client, "rest")).build();
        server.expect(requestTo("https://appleid.apple.com/auth/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body(MARKER));

        assertSafeLog(AppleOAuthClient.class, "400", () -> {
            var error = assertThrows(BusinessException.class, () -> client.exchange("test-code"));
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
        });
        server.verify();
    }

    @Test
    void tokenVerificationDoesNotLogExceptionMessage() {
        var properties = new AppleProperties();
        properties.setClientId("test-client");
        var verifier = new AppleTokenVerifier(properties, mock(AppleNonceService.class));
        var decoder = mock(JwtDecoder.class);
        ReflectionTestUtils.setField(verifier, "jwtDecoder", decoder);
        when(decoder.decode("test-token")).thenThrow(new JwtException(MARKER));

        assertSafeLog(AppleTokenVerifier.class, "JwtException", () -> {
            var error = assertThrows(BusinessException.class, () -> verifier.verifyClaims("test-token", "test-nonce"));
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
        });
    }

    @Test
    void revocationRetryDoesNotLogRawException() {
        var repository = mock(AppleCredentialRepository.class);
        var service = mock(AppleCredentialService.class);
        when(repository.findPendingIds(any())).thenReturn(List.of(7L, 8L));
        doThrow(new IllegalStateException(MARKER)).when(service).revokePending(7L);
        var scheduler = new AppleRevocationScheduler(repository, service);

        assertSafeLog(AppleRevocationScheduler.class, "IllegalStateException", scheduler::retryPendingRevocations);
        verify(service).revokePending(8L);
    }

    private void assertSafeLog(Class<?> source, String expected, Runnable action) {
        var logger = (Logger) LoggerFactory.getLogger(source);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            assertThat(appender.list).hasSize(1);
            var event = appender.list.getFirst();
            assertThat(event.getFormattedMessage()).contains(expected).doesNotContain(MARKER);
            assertThat(event.getThrowableProxy()).isNull();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
