package com.irummate.domain.auth.service;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

@Component
public class ReviewLoginCredentials {
    private static final String DOMAIN = "@irummate.com";
    private static final Pattern BCRYPT_HASH = Pattern.compile("\\$2[aby]\\$12\\$[./A-Za-z0-9]{53}");

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final Semaphore passwordChecks = new Semaphore(1);
    private final Map<String, String> hashes;

    public ReviewLoginCredentials(
            @Value("${REVIEW_LOGIN_A_HASH:}") String a,
            @Value("${REVIEW_LOGIN_B_HASH:}") String b,
            @Value("${REVIEW_LOGIN_C_HASH:}") String c,
            @Value("${REVIEW_LOGIN_GOOGLE_A_HASH:}") String googleA,
            @Value("${REVIEW_LOGIN_GOOGLE_B_HASH:}") String googleB,
            @Value("${REVIEW_LOGIN_GOOGLE_C_HASH:}") String googleC) {
        hashes = Map.of(
                "irummate.review.a", a, "irummate.review.b", b, "irummate.review.c", c,
                "irummate.review.google.a", googleA, "irummate.review.google.b", googleB,
                "irummate.review.google.c", googleC);
        if (hashes.values().stream().anyMatch(hash -> !hash.isEmpty() && !BCRYPT_HASH.matcher(hash).matches())) {
            throw new IllegalArgumentException("Review login hashes must be BCrypt hashes with cost 12");
        }
    }

    public String verify(String email, String password) {
        String identity = email.strip().toLowerCase(Locale.ROOT);
        if (identity.endsWith(DOMAIN)) {
            identity = identity.substring(0, identity.length() - DOMAIN.length());
        }
        String hash = hashes.getOrDefault(identity, "");
        if (hash.isEmpty() || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (!passwordChecks.tryAcquire()) {
            throw new BusinessException(ErrorCode.REVIEW_LOGIN_BUSY);
        }
        try {
            if (!encoder.matches(password, hash)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED);
            }
            return identity;
        } finally {
            passwordChecks.release();
        }
    }
}
