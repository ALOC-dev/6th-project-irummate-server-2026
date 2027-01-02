package com.irummate.domain.auth.service;

import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewLoginCredentialsTest {
    @Test
    void acceptsOnlyConfiguredIdentitiesAndTheirPassword() {
        String password = "review-test-password-only";
        String hash = new BCryptPasswordEncoder(12).encode(password);
        String googlePassword = "review-google-test-password-only";
        String googleHash = new BCryptPasswordEncoder(12).encode(googlePassword);
        var credentials = new ReviewLoginCredentials("", hash, "", "", googleHash, "");

        assertThat(credentials.verify("IRUMMATE.REVIEW.B@irummate.com", password)).isEqualTo("irummate.review.b");
        assertThat(credentials.verify("IRUMMATE.REVIEW.GOOGLE.B@irummate.com", googlePassword))
                .isEqualTo("irummate.review.google.b");
        assertThatThrownBy(() -> credentials.verify("irummate.review.google.b", password))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        assertThatThrownBy(() -> credentials.verify("irummate.review.b", "wrong-password"))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        assertThatThrownBy(() -> credentials.verify("irummate.review.a", password))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        assertThatThrownBy(() -> credentials.verify("irummate.review.peer.b", password))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
    }
}
