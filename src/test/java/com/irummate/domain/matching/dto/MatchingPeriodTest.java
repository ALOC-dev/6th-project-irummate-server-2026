package com.irummate.domain.matching.dto;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class MatchingPeriodTest {
    private static final LocalDateTime SURVEY = LocalDateTime.of(2027, 2, 1, 9, 30);
    private static final LocalDateTime START = LocalDateTime.of(2027, 2, 1, 14, 15);
    private static final LocalDateTime END = LocalDateTime.of(2027, 2, 1, 18, 45);
    private final MatchingPeriod period = new MatchingPeriod(SURVEY, START, END);

    @Test
    void opensMatchingAtExactStartAndClosesAtExactEnd() {
        assertThat(period.isMatchOpen(START.minusNanos(1))).isFalse();
        assertThat(period.isMatchOpen(START)).isTrue();
        assertThat(period.isMatchOpen(END.minusNanos(1))).isTrue();
        assertThat(period.isMatchOpen(END)).isFalse();
        assertThat(period.isMatchOpen(END.plusMinutes(1))).isFalse();
    }

    @Test
    void opensSurveyAtConfiguredMinuteAndClosesAtMatchingEnd() {
        assertThat(period.isSurveyOpen(SURVEY.minusSeconds(1))).isFalse();
        assertThat(period.isSurveyOpen(SURVEY)).isTrue();
        assertThat(period.isSurveyOpen(START)).isTrue();
        assertThat(period.isSurveyOpen(END.minusSeconds(1))).isTrue();
        assertThat(period.isSurveyOpen(END)).isFalse();
    }

    @Test
    void surveyEditingEndsAtExactMatchingStart() {
        assertThat(period.isSurveyEditable(START.minusSeconds(1))).isTrue();
        assertThat(period.isSurveyEditable(START)).isFalse();
    }
}
