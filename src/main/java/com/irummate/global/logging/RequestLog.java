package com.irummate.global.logging;

import com.irummate.global.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** 보안 필터의 거절과 컨트롤러의 처리 결과를 같은 요청 ID로 한 번만 기록한다. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLog extends OncePerRequestFilter {
    static final String HEADER = "X-Request-ID";
    private static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    private static final ThreadLocal<Map<String, Object>> CURRENT = new ThreadLocal<>();

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static void tokenRejected(ErrorCode error) {
        put("tokenErrorCode", error.name());
    }

    public static void changed(boolean changed) {
        put("changed", changed);
    }

    public static void error(ErrorCode error) {
        put("errorCode", error.name());
    }

    public static void exception(Throwable cause) {
        put("exception", cause.getClass().getSimpleName());
        if (cause instanceof software.amazon.awssdk.services.s3.model.S3Exception s3) {
            put("provider", "S3");
            put("providerHttpStatus", s3.statusCode());
        }
        for (StackTraceElement frame : cause.getStackTrace()) {
            if (frame.getClassName().startsWith("com.irummate.")) {
                put("location", frame.getFileName() + ":" + frame.getLineNumber());
                break;
            }
        }
    }

    public static void revoked(int count) {
        if (count > 0) put("sessionsRevoked", count);
    }

    public static void loginResult(Enum<?> status) {
        put("result", status.name());
    }

    public static void stage(String provider, String stage) {
        put("provider", provider);
        put("stage", stage);
        put("stageStart", System.nanoTime());
    }

    static void put(String key, Object value) {
        var fields = CURRENT.get();
        if (fields != null && value != null) fields.put(key, value);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        String id = request.getHeader(HEADER);
        if (!validId(id)) id = UUID.randomUUID().toString().replace("-", "");
        String previous = MDC.get("requestId");
        MDC.put("requestId", id);
        var fields = new LinkedHashMap<String, Object>();
        CURRENT.set(fields);
        response.setHeader(HEADER, id);
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } catch (IOException | ServletException | RuntimeException ex) {
            exception(ex);
            throw ex;
        } finally {
            try {
                record(request, completed ? response.getStatus() : 500, fields, (System.nanoTime() - start) / 1_000_000);
            } finally {
                CURRENT.remove();
                if (previous == null) MDC.remove("requestId");
                else MDC.put("requestId", previous);
            }
        }
    }

    private static void record(HttpServletRequest request, int status, Map<String, Object> fields, long duration) {
        // 경로 변수 대신 MVC가 선택한 컨트롤러와 메서드 이름을 기록한다.
        Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        String action = handler instanceof HandlerMethod h
                ? h.getMethod().getDeclaringClass().getSimpleName() + "." + h.getMethod().getName() : "unmapped";
        boolean login = switch (action) {
            case "AuthController.kakaoCallback", "AuthController.appleLogin", "AuthController.reviewLogin" -> true;
            default -> false;
        };
        if (status < 400 && action.equals("ChatController.markMessagesAsRead")) {
            Operations.read();
            if (duration < 1000) return;
        }
        boolean mutation = switch (request.getMethod()) {
            case "POST", "PUT", "PATCH", "DELETE" -> !action.equals("AuthController.refresh");
            default -> false;
        };
        if (!login && !mutation && status < 400 && duration < 1000 && fields.isEmpty()
                && !action.startsWith("Admin") && !request.getRequestURI().startsWith("/api/admin/")) return;
        if (login) {
            fields.putIfAbsent("provider", switch (action) {
                case "AuthController.kakaoCallback" -> "KAKAO";
                case "AuthController.appleLogin" -> "APPLE";
                default -> "REVIEW";
            });
            fields.putIfAbsent("stage", "INPUT");
        }
        Object stageStart = fields.remove("stageStart");
        if (stageStart instanceof Long start) fields.put("stageMs", (System.nanoTime() - start) / 1_000_000);
        fields.put("action", action);
        fields.put("httpStatus", status);
        fields.put("durationMs", duration);
        if (status >= 400) fields.put("result", "FAILED");
        else fields.putIfAbsent("result", "OK");
        Operations.event(login ? "login" : "request", fields);
    }
}
