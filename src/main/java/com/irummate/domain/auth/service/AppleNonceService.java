package com.irummate.domain.auth.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

@Service
public class AppleNonceService {
    private final SecureRandom random = new SecureRandom();
    private final Cache<String, Boolean> issued = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(5))
            .maximumSize(100_000)
            .build();

    public String issue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        issued.put(nonce, Boolean.TRUE);
        return nonce;
    }

    public void consume(String nonce) {
        if (nonce == null || issued.asMap().remove(nonce) == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "유효하지 않거나 사용한 Apple nonce입니다.");
        }
    }
}
