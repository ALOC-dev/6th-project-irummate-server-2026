package com.irummate.domain.chatbot.service;

import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class FaqQuestionServiceTest {
    @Test
    void rejectsOverflowBeforeChargingAndReleasesPermitWhenRequestCompletes() throws Exception {
        var chat = mock(FaqChatService.class);
        var repository = mock(DormitoryFaqRepository.class);
        var quota = mock(FaqDailyQuota.class);
        var questions = new FaqQuestionService(chat, repository, quota, Clock.systemUTC(), 1, 5, Duration.ofSeconds(15));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(repository.existsByIsActiveTrueAndEmbeddingIsNotNull()).thenReturn(true);
        when(chat.chat(eq("first"), any(FaqRequestBudget.class))).thenAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return "answer";
        });
        when(chat.chat(eq("second"), any(FaqRequestBudget.class))).thenReturn("next answer");

        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> questions.ask(1L, "first"));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> questions.ask(2L, "second")).isInstanceOfSatisfying(FaqLimitException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.FAQ_BUSY));
                verify(quota, never()).reserve(2L);
            } finally {
                release.countDown();
            }
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("answer");
            assertThat(questions.ask(2L, "second")).isEqualTo("next answer");
            verify(quota).reserve(2L);
        }
    }
}
