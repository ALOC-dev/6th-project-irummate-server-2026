package com.irummate.domain.matching.dto;

import com.irummate.domain.matching.entity.MatchingConfig;

import java.time.LocalDateTime;

public record MatchingPeriod(
        LocalDateTime surveyStartDate,
        LocalDateTime matchStartDate,
        LocalDateTime matchEndDate
) {

    public static MatchingPeriod from(MatchingConfig config) {
        return new MatchingPeriod(
                config.getSurveyStartDate(),
                config.getMatchStartDate(),
                config.getMatchEndDate()
        );
    }

    // 매칭 가능 기간: 시작 시각 포함, 종료 시각 제외
    public boolean isMatchOpen(LocalDateTime now) {
        return !now.isBefore(matchStartDate) && now.isBefore(matchEndDate);
    }

    // 설문 가능 기간: 설문 시작 시각 포함, 매칭 종료 시각 제외
    public boolean isSurveyOpen(LocalDateTime now) {
        return !now.isBefore(surveyStartDate) && now.isBefore(matchEndDate);
    }

    // 설문 수정 가능: 매칭 시작 시각 전까지
    public boolean isSurveyEditable(LocalDateTime now) {
        return now.isBefore(matchStartDate);
    }
}
