package com.irummate.domain.chatbot.service;

import com.irummate.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

@Service
public class FaqDailyQuota {
    private static final long SERVICE_SCOPE = 0L;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String RESERVE = """
            INSERT INTO faq_daily_usage(usage_date, user_scope, used_count) VALUES (?, ?, 1)
            ON CONFLICT (usage_date, user_scope) DO UPDATE
            SET used_count = faq_daily_usage.used_count + 1
            WHERE faq_daily_usage.used_count < ?
            """;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int userLimit;
    private final int serviceLimit;

    public FaqDailyQuota(JdbcTemplate jdbc, Clock clock,
                         @Value("${faq.ask.user-daily-limit:10}") int userLimit,
                         @Value("${faq.ask.service-daily-limit:500}") int serviceLimit) {
        if (userLimit < 1 || serviceLimit < 1) {
            throw new IllegalArgumentException("FAQ daily limits must be positive");
        }
        this.jdbc = jdbc;
        this.clock = clock;
        this.userLimit = userLimit;
        this.serviceLimit = serviceLimit;
    }

    @Transactional
    public void reserve(long userId) {
        if (userId <= SERVICE_SCOPE) {
            throw new IllegalArgumentException("FAQ quota requires an authenticated user ID");
        }
        var now = clock.instant().atZone(SEOUL);
        LocalDate day = now.toLocalDate();
        long retryAfter = day.plusDays(1).atStartOfDay(SEOUL).toEpochSecond() - now.toEpochSecond();

        // The same lock order is used for every request. If the service cap rejects,
        // the exception also rolls back the user's reservation.
        if (jdbc.update(RESERVE, day, userId, userLimit) == 0) {
            throw new FaqLimitException(ErrorCode.FAQ_USER_DAILY_LIMIT_EXCEEDED, retryAfter);
        }
        if (jdbc.update(RESERVE, day, SERVICE_SCOPE, serviceLimit) == 0) {
            throw new FaqLimitException(ErrorCode.FAQ_DAILY_LIMIT_EXCEEDED, retryAfter);
        }
    }

    // 자정 직전 시작해 늦게 커밋된 요청과 서버 중단 중 누락된 기록도 다음 실행에서 정리한다.
    @Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")
    public void deleteExpiredUsage() {
        LocalDate today = clock.instant().atZone(SEOUL).toLocalDate();
        jdbc.update("DELETE FROM faq_daily_usage WHERE usage_date < ?", today);
    }

    @Transactional
    public void deleteByUserId(long userId) {
        if (userId > SERVICE_SCOPE) {
            jdbc.update("DELETE FROM faq_daily_usage WHERE user_scope = ?", userId);
        }
    }
}
