package com.irummate.domain.user.service;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;

@Slf4j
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
        try {
            var response = client.post()
                    .uri(MESSAGE_LOOKUP)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Octomo " + apiKey)
                    .body(new LookupRequest(phoneNumber, messageBody, 5))
                    .retrieve()
                    .body(LookupResponse.class);
            if (response == null || response.exists() == null) {
                throw new BusinessException(ErrorCode.PHONE_VERIFICATION_UNAVAILABLE);
            }
            return response.exists();
        } catch (RestClientException e) {
            log.warn("옥토모 문자 조회 실패. type={}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.PHONE_VERIFICATION_UNAVAILABLE);
        }
    }

    private record LookupRequest(String mobileNum, String text, int withinMinutes) {}
    private record LookupResponse(Boolean exists) {}
}
