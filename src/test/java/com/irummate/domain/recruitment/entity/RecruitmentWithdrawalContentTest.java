package com.irummate.domain.recruitment.entity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class RecruitmentWithdrawalContentTest {
    private final LocalDateTime cancelledAt = LocalDateTime.of(2026, 12, 28, 12, 0);

    @Test
    void replacesUserEnteredReasonAndPreservesCancellationHistoryOnRepeatedCleanup() {
        var post = cancelled("사용자가 직접 입력한 취소 사유");

        post.removeAuthorContent();
        post.removeAuthorContent();

        assertThat(post.getCancelReason()).isEqualTo("탈퇴한 사용자가 취소한 활동입니다.");
        assertHistoryPreserved(post);
    }

    @ParameterizedTest
    @EnumSource(RecruitmentCancelReason.class)
    void preservesSystemCancellationReason(RecruitmentCancelReason reason) {
        var post = cancelled(reason.name());

        post.removeAuthorContent();

        assertThat(post.getCancelReason()).isEqualTo(reason.name());
        assertHistoryPreserved(post);
    }

    @Test
    void preservesMissingCancellationReason() {
        var post = cancelled(null);

        post.removeAuthorContent();

        assertThat(post.getCancelReason()).isNull();
        assertHistoryPreserved(post);
    }

    private Recruitments cancelled(String reason) {
        var post = Recruitments.builder()
                .title("모집글")
                .status(RecruitmentStatus.OPEN)
                .visibility(RecruitmentVisibility.VISIBLE)
                .activityAt(cancelledAt.plusHours(1))
                .build();
        post.cancel(reason, cancelledAt);
        return post;
    }

    private void assertHistoryPreserved(Recruitments post) {
        assertThat(post.getStatus()).isEqualTo(RecruitmentStatus.CANCELLED);
        assertThat(post.getCanceledAt()).isEqualTo(cancelledAt);
        assertThat(post.getTitle()).isEqualTo(Recruitments.WITHDRAWN_TITLE);
        assertThat(post.isVisible()).isFalse();
    }
}
