package com.irummate.global.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import com.irummate.domain.auth.controller.AuthController;
import com.irummate.domain.auth.service.AuthService;
import com.irummate.domain.auth.service.SignupService;
import com.irummate.global.config.KakaoProperties;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.exception.GlobalExceptionController;
import com.irummate.global.security.SecurityErrorResponseWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OperationalLoggingTest {
    private static final String ID = "ba".repeat(16);
    private static final String TOKEN = "https://kauth.kakao.com/oauth/token";
    private static final String USER = "https://kapi.kakao.com/v2/user/me";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final RestTemplate rest = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(rest).build();
    private final SignupService signup = mock(SignupService.class);
    private final AuthService auth = new AuthService(new KakaoProperties(), null, null, null, signup,
            null, null, null, null, null, null, null, rest);
    private final Logger logger = (Logger) LoggerFactory.getLogger(Operations.class);
    private final LoggerContext context = new LoggerContext();
    private final RequestLog filter = new RequestLog();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private OperationalAppender appender;
    @TempDir Path directory;

    @BeforeEach
    void configure() throws Exception {
        context.setMDCAdapter(MDC.getMDCAdapter());
        context.putProperty("IRUM_LOG_DIRECTORY", directory.toString());
        context.putProperty("IRUM_ENV", "test");
        context.putProperty("BUILD_SHA", "a".repeat(40));
        var configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(getClass().getResource("/logback-ops.xml"));
        context.start();
        appender = (OperationalAppender) context.getLogger("ROOT").getAppender("OPS");
        assertThat(appender.isStarted()).isTrue();
        logger.addAppender(appender);
    }

    @AfterEach
    void cleanup() {
        logger.detachAppender(appender);
        context.stop();
        MDC.clear();
    }

    private List<JsonNode> read() throws Exception {
        appender.stop();
        var lines = Files.readAllLines(directory.resolve("events.jsonl"));
        assertThat(lines).allSatisfy(line -> assertThat(line).doesNotContain("SECRET", "127.0.0.1"));
        return lines.stream().map(JSON::readTree).filter(n -> !n.path("event").asString().equals("start")).toList();
    }

    private JsonNode login(int status) throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/auth/kakao/callback");
        request.setQueryString("code=SECRET");
        request.addHeader(RequestLog.HEADER, ID);
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,
                new HandlerMethod(mock(AuthController.class), AuthController.class.getMethod("kakaoCallback", String.class)));
        var errors = new GlobalExceptionController();
        MDC.put("requestId", "outer");
        filter.doFilter(request, response, (req, res) -> {
            try {
                auth.loginWithKakao("SECRET");
            } catch (BusinessException error) {
                response.setStatus(errors.handleBusinessException(error).getStatusCode().value());
            } catch (DataAccessResourceFailureException error) {
                response.setStatus(errors.handleDatabaseBusy(error).getStatusCode().value());
            }
        });
        server.verify();
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader(RequestLog.HEADER)).isEqualTo(ID);
        assertThat(MDC.get("requestId")).isEqualTo("outer");
        var rows = read();
        assertThat(rows).hasSize(1);
        var row = rows.getFirst();
        assertThat(row.path("requestId").asString()).isEqualTo(ID);
        assertThat(row.path("event").asString()).isEqualTo("login");
        assertThat(row.path("provider").asString()).isEqualTo("KAKAO");
        assertThat(row.path("result").asString()).isEqualTo("FAILED");
        assertThat(row.path("env").asString()).isEqualTo("test");
        return row;
    }

    private void tokenSuccess() {
        server.expect(requestTo(TOKEN)).andRespond(withSuccess("{\"access_token\":\"SECRET\"}", MediaType.APPLICATION_JSON));
    }

    @ParameterizedTest
    @CsvSource({"TOKEN,400,400,INVALID_INPUT", "TOKEN,429,500,KAKAO_API_ERROR",
            "USER_INFO,401,500,KAKAO_API_ERROR", "USER_INFO,503,500,KAKAO_API_ERROR"})
    void providerFailure(String stage, int upstream, int status, String code) throws Exception {
        boolean token = stage.equals("TOKEN");
        if (!token) tokenSuccess();
        server.expect(requestTo(token ? TOKEN : USER)).andRespond(withStatus(HttpStatus.valueOf(upstream))
                .body(token ? "{\"error_code\":\"KOE237\",\"error_description\":\"SECRET\"}"
                        : "{\"code\":-401,\"msg\":\"SECRET\"}"));
        var row = login(status);
        assertThat(row.path("stage").asString()).isEqualTo(stage);
        assertThat(row.path("errorCode").asString()).isEqualTo(code);
        assertThat(row.path("providerHttpStatus").asInt()).isEqualTo(upstream);
        assertThat(row.path("providerCode").asString()).isEqualTo(token ? "KOE237" : "-401");
    }

    @Test
    void signupRequiredAndWebsocketFailuresRemainDistinct() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/auth/kakao/callback");
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE,
                new HandlerMethod(mock(AuthController.class), AuthController.class.getMethod("kakaoCallback", String.class)));
        filter.doFilter(request, response, (req, res) -> {
            RequestLog.stage("KAKAO", "SIGNUP");
            RequestLog.loginResult(com.irummate.domain.auth.dto.LoginResponseDto.Status.SIGNUP_REQUIRED);
        });
        Operations.failure("CHAT_DELIVERY", new IllegalStateException("SECRET"));
        Operations.sent();
        new Operations().heartbeat();
        var rows = read();
        assertThat(rows).hasSize(3);
        assertThat(rows.getFirst().path("result").asString()).isEqualTo("SIGNUP_REQUIRED");
        assertThat(rows.get(1).path("action").asString()).isEqualTo("CHAT_DELIVERY");
        assertThat(rows.get(1).has("requestId")).isFalse();
        assertThat(rows.getLast().path("chatSent").asInt()).isPositive();
    }

    @Test
    void timeoutHasNoInventedStatus() throws Exception {
        server.expect(requestTo(TOKEN)).andRespond(withException(new SocketTimeoutException("SECRET")));
        var row = login(500);
        assertThat(row.path("reason").asString()).isEqualTo("TIMEOUT");
        assertThat(row.has("providerHttpStatus")).isFalse();
    }

    @Test
    void missingUserBody() throws Exception {
        tokenSuccess();
        server.expect(requestTo(USER)).andRespond(withNoContent());
        var row = login(500);
        assertThat(row.path("stage").asString()).isEqualTo("USER_INFO");
        assertThat(row.path("reason").asString()).isEqualTo("INVALID_BODY");
        assertThat(row.path("providerHttpStatus").asInt()).isEqualTo(204);
    }

    @Test
    void databaseAfterKakaoSuccess() throws Exception {
        tokenSuccess();
        server.expect(requestTo(USER)).andRespond(withSuccess("{\"id\":123}", MediaType.APPLICATION_JSON));
        when(signup.lockForLogin(any(), any())).thenThrow(new DataAccessResourceFailureException("SECRET"));
        var row = login(ErrorCode.DATABASE_BUSY.getHttpStatus().value());
        assertThat(row.path("stage").asString()).isEqualTo("SESSION");
        assertThat(row.path("errorCode").asString()).isEqualTo("DATABASE_BUSY");
        assertThat(row.has("providerHttpStatus")).isFalse();
    }

    @Test
    void securityRejectionAndFrameworkWarningOmitInputs() throws Exception {
        var req = new MockHttpServletRequest("GET", "/api/users/SECRET");
        req.addHeader(RequestLog.HEADER, "SECRET");
        filter.doFilter(req, response, (request, res) ->
                new SecurityErrorResponseWriter(JSON).write(response, ErrorCode.UNAUTHORIZED));
        assertThat(response.getHeader(RequestLog.HEADER)).matches("[0-9a-f]{32}");
        assertThat(MDC.get("requestId")).isNull();
        context.getLogger("org.example.Test").warn("body=SECRET", new IllegalStateException("SECRET"));
        var rows = read();
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().path("httpStatus").asInt()).isEqualTo(401);
        assertThat(rows.getLast().path("exception").asString()).contains("IllegalStateException");
        assertThat(ProviderFailure.providerCode("{\"error_code\":\"SECRET\"}".getBytes())).isNull();
        assertThat(ProviderFailure.providerCode(new byte[4097])).isNull();
    }

    @Test
    void nonessentialReadsAreOmittedAndMutationsRecordedAfterCompletion() throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/api/notices"), response, (req, res) -> {});
        filter.doFilter(new MockHttpServletRequest("DELETE", "/api/users/SECRET"), response,
                (req, res) -> response.setStatus(204));
        var rows = read();
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().path("httpStatus").asInt()).isEqualTo(204);
    }

    @Test
    void rotateOnRestartAndRecoverFromFullQueueAndUnavailableDirectory() throws Exception {
        appender.stop();
        var file = directory.resolve("events.jsonl");
        Files.setLastModifiedTime(file, FileTime.from(Instant.EPOCH));
        var writer = new OperationalAppender();
        writer.setContext(context);
        writer.setDirectory(directory.toString());
        writer.start();
        writer.stop();
        try (var archives = Files.list(directory)) {
            assertThat(archives.filter(p -> p.getFileName().toString().startsWith("events-")).count()).isEqualTo(1);
        }
        var unavailable = directory.resolve("missing");
        writer = new OperationalAppender();
        writer.setContext(context);
        writer.setDirectory(unavailable.toString());
        writer.start();
        logger.addAppender(writer);
        boolean previous = logger.isAdditive();
        try {
            logger.setAdditive(false);
            for (int i = 0; i < 800; i++) Operations.event("probe", Map.of("index", i));
            Files.createDirectory(unavailable);
        } finally {
            logger.setAdditive(previous);
            logger.detachAppender(writer);
            writer.stop();
        }
        assertThat(Files.readString(unavailable.resolve("events.jsonl"))).contains("log_loss", "importantFull", "writeFailed");
    }
}
