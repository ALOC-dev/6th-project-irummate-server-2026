package com.irummate.domain.user.service;

import com.irummate.global.logging.ProviderFailure;
import com.irummate.global.logging.RequestLog;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;

@Component
public class OctomoClient {
    static final String RECIPIENT = "1666-3538";
    private static final String MESSAGE_LOOKUP = "https://api.octoverse.kr/octomo/v1/public/message/exists";

    private final RestClient client;
    private final String apiKey;

    public OctomoClient(@Value("${OCTOMO_API_KEY:}") String apiKey) {
        this.apiKey = apiKey.strip();
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
        );
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.client = RestClient.builder().requestFactory(requestFactory).build();
    }

    void requireConfigured() {
        if (apiKey.isEmpty()) {
            throw new BusinessException(ErrorCode.PHONE_VERIFICATION_UNAVAILABLE);
        }
    }

    boolean hasMessage(String phoneNumber, String messageBody) {
        RequestLog.stage("OCTOMO", "LOOKUP");
        try {
            var response = client.post()
                    .uri(MESSAGE_LOOKUP)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Octomo " + apiKey)
                    .body(new LookupRequest(phoneNumber, messageBody, 5))
                    .retrieve()
                    .toEntity(LookupResponse.class);
            if (response.getBody() == null || response.getBody().exists() == null) {
                ProviderFailure.invalidBody(response.getStatusCode().value());
                throw new BusinessException(ErrorCode.PHONE_VERIFICATION_UNAVAILABLE);
            }
            return response.getBody().exists();
        } catch (RestClientException e) {
            ProviderFailure.record(e);
            throw new BusinessException(ErrorCode.PHONE_VERIFICATION_UNAVAILABLE);
        }
    }

    private record LookupRequest(String mobileNum, String text, int withinMinutes) {}
    private record LookupResponse(Boolean exists) {}
}
