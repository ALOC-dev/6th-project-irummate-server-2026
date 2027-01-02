package com.irummate.global.logging;

import com.irummate.global.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.web.client.RestClientResponseException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import com.openai.errors.OpenAIServiceException;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

@Component
@Profile("serverlogs")
public class Operations {
    private static final Logger LOG = LoggerFactory.getLogger(Operations.class);
    private static final LongAdder connections = new LongAdder();
    private static final LongAdder messages = new LongAdder();
    private static final LongAdder reads = new LongAdder();

    // 서버 코드에서 정한 이름과 숫자만 수집한다. 원본 예외나 요청 객체를 넘기지 않는다.
    record Entry(String name, Map<String, Object> fields, boolean important) {}

    static void event(String name, Map<String, Object> fields) {
        LOG.info("{}", new Entry(name, Map.copyOf(fields), true));
    }

    private static void providerStatus(Map<String, Object> fields, Throwable failure) {
        if (failure instanceof RestClientResponseException response)
            fields.put("providerHttpStatus", response.getStatusCode().value());
        if (failure instanceof OpenAIServiceException openAI)
            fields.put("providerHttpStatus", openAI.statusCode());
        if (failure instanceof S3Exception s3)
            fields.put("providerHttpStatus", s3.statusCode());
    }

    public static void limit(String action, long count) {
        event("batch_limit", Map.of("action", action, "count", count));
    }

    public static void failure(String action, Throwable failure) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("action", action);
        fields.put("exception", failure.getClass().getSimpleName());
        if (failure instanceof BusinessException business) fields.put("errorCode", business.getErrorCode().name());
        providerStatus(fields, failure);
        event("failure", fields);
    }

    public static void calendar(long jobId, int attempt, String stage, Throwable failure) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("jobId", jobId);
        fields.put("attempt", attempt);
        fields.put("stage", stage);
        fields.put("exception", failure.getClass().getSimpleName());
        providerStatus(fields, failure);
        event("calendar_failure", fields);
    }

    public static void push(long sent, long retried, long failed, long skipped, String code, long durationMs) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sent", sent);
        fields.put("retry", retried);
        fields.put("failed", failed);
        fields.put("skipped", skipped);
        fields.put("durationMs", durationMs);
        if (code != null && code.matches("[A-Z_]{1,64}")) fields.put("reason", code);
        LOG.info("{}", new Entry("fcm_batch", fields, retried + failed > 0));
    }

    public static void slowCall(String action, long start) {
        long ms = (System.nanoTime() - start) / 1_000_000;
        if (ms >= 1000) LOG.info("{}", new Entry("slow_call", Map.of("action", action, "durationMs", ms), false));
    }

    public static void batch(String action, long count) {
        if (count > 0) LOG.info("{}", new Entry("batch", Map.of("action", action, "count", count), false));
    }

    public static void summary(String name, Map<String, Number> counts) {
        LOG.info("{}", new Entry(name, Map.copyOf(counts), false));
    }

    public static void sent() { messages.increment(); }
    public static void read() { reads.increment(); }

    @EventListener
    void connected(SessionConnectedEvent event) { connections.increment(); }

    @EventListener
    void disconnected(SessionDisconnectEvent event) {
        int code = event.getCloseStatus().getCode();
        if (code != 1000 && code != 1001) event("ws_disconnect", Map.of("code", code));
    }

    @Scheduled(fixedRate = 60000, initialDelay = 60000)
    void heartbeat() {
        summary("minute", Map.of("wsConnected", connections.sumThenReset(),
                "chatSent", messages.sumThenReset(), "chatRead", reads.sumThenReset()));
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() { event("ready", Map.of()); }

    @EventListener(ContextClosedEvent.class)
    void stopping() { event("stopping", Map.of()); }
}
