package com.irummate.global.logging;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.regex.Pattern;

/** 공급자의 오류 본문은 허용된 코드만 추출하고 즉시 버린다. */
public final class ProviderFailure {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern CODE = Pattern.compile("KOE[0-9]{3}|-?[0-9]{1,6}");

    private ProviderFailure() {}

    public static void record(RestClientException failure) {
        RequestLog.put("exception", failure.getClass().getSimpleName());
        if (failure instanceof RestClientResponseException response) {
            RequestLog.put("providerHttpStatus", response.getStatusCode().value());
            RequestLog.put("reason", "HTTP");
            RequestLog.put("providerCode", providerCode(response.getResponseBodyAsByteArray()));
        } else if (failure instanceof ResourceAccessException) {
            Throwable cause = failure.getMostSpecificCause();
            String reason = switch (cause) {
                case SocketTimeoutException ignored -> "TIMEOUT";
                case HttpTimeoutException ignored -> "TIMEOUT";
                case ConnectException ignored -> "CONNECT";
                default -> "IO";
            };
            RequestLog.put("reason", reason);
        } else {
            RequestLog.put("reason", "RESPONSE_ERROR");
        }
    }

    public static void invalidBody(int status) {
        RequestLog.put("providerHttpStatus", status);
        RequestLog.put("reason", "INVALID_BODY");
    }

    static String providerCode(byte[] body) {
        if (body.length == 0 || body.length > 4096) return null;
        try {
            var json = JSON.readTree(body);
            var code = json.has("error_code") ? json.path("error_code") : json.path("code");
            String value = code.asString("");
            return CODE.matcher(value).matches() ? value : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
