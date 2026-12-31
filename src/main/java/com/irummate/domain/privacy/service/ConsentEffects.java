package com.irummate.domain.privacy.service;
import com.irummate.domain.privacy.entity.ConsentType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.irummate.domain.privacy.entity.ConsentType.*;

@Service
@RequiredArgsConstructor
@Transactional
public class ConsentEffects {
    private final JdbcTemplate jdbc;
    private final java.time.Clock clock;

    public void withdraw(Long userId, ConsentType type) {
        switch (type) {
            case CERTIFICATION_COLLECTION -> {
                invalidateContact(userId);
                endRecommendations(userId);
                jdbc.update("""
                        insert into certification_image_cleanup(image_key, due_at)
                        select image_key, now() from certifications where user_id = ? and image_key is not null
                        on conflict (image_key) do update set due_at = now()
                        """, userId);
                jdbc.update("delete from certifications where user_id = ?", userId);
            }
            case SURVEY_COLLECTION -> deleteSurvey(userId, false);
            case SURVEY_INTRO_COLLECTION -> deleteSurvey(userId, true);
            case MATCH_PROFILE_PROVISION -> endRecommendations(userId);
            default -> throw new IllegalArgumentException(type.name());
        }
    }

    public void deleteSurvey(Long userId, boolean introductionOnly) {
        if (introductionOnly) {
            jdbc.update("update user_preferences set introduce = null where user_id = ?", userId);
            return;
        }
        endRecommendations(userId);
        jdbc.update("delete from user_preferences where user_id = ?", userId);
    }

    // MATCH 방의 FK와 상호 확정은 보존하고 설문에 연결된 추천 데이터만 제거한다.
    private void endRecommendations(Long actor) {
        jdbc.update("""
                update match_requests set user_low_preferences_id = null, user_high_preferences_id = null,
                    match_percentage = null, user_low_recommended_at = null, user_high_recommended_at = null,
                    user_low_replenished = false, user_high_replenished = false,
                    user_low_status = case when pair_ref is null then 'CLOSED' else user_low_status end,
                    user_high_status = case when pair_ref is null then 'CLOSED' else user_high_status end
                where active_pair = true and (user_low_id = ? or user_high_id = ?)
                """, actor, actor);
    }

    // 일정이 바뀌어도 이전 설문의 보유 기한을 연장하지 않는다.
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void purgeExpiredSurveys() {
        var expired = jdbc.queryForList("""
                select user_id from user_preferences where retention_until <= now()
                order by user_id limit 100 for update skip locked
                """, Long.class);
        for (Long userId : expired) deleteSurvey(userId, false);
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
    public void expirePreviousSemesters() {
        expireBefore(java.time.LocalDate.now(clock));
    }

    public void expireBefore(java.time.LocalDate today) {
        String semester = today.getYear() + (today.getMonthValue() <= 6 ? "-1" : "-2");
        jdbc.update("""
                insert into certification_image_cleanup(image_key, due_at)
                select image_key, now() from certifications where semester < ? and image_key is not null
                on conflict (image_key) do update set due_at = now()
                """, semester);
        jdbc.update("delete from certifications where semester < ?", semester);
        var start = today.withMonth(today.getMonthValue() <= 6 ? 1 : 7).withDayOfMonth(1).atStartOfDay();
        jdbc.update("""
                update match_requests set active_pair = null, pair_ref = null, contact_revision = null,
                    confirmed_semester = null, user_low_preferences_id = null, user_high_preferences_id = null,
                    user_low_status = 'CLOSED', user_high_status = 'CLOSED', match_percentage = null,
                    user_low_recommended_at = null, user_high_recommended_at = null,
                    user_low_replenished = false, user_high_replenished = false
                where active_pair = true and created_at < ?
                """, start);
    }

    public void scheduleImageDeletion(String key) {
        if (key == null) return;
        jdbc.update("""
                insert into certification_image_cleanup(image_key, due_at) values (?, now())
                on conflict (image_key) do update set due_at = now()
                """, key);
    }

    public void invalidateContact(Long actor) {
        jdbc.update("""
                update match_requests set contact_revision = contact_revision + 1
                where pair_ref is not null and (user_low_id = ? or user_high_id = ?)
                """, actor, actor);
    }

    public void invalidatePair(Long a, Long b) {
        jdbc.update("""
                update match_requests set contact_revision = contact_revision + 1
                where pair_ref is not null and user_low_id = ? and user_high_id = ?
                """, Math.min(a, b), Math.max(a, b));
    }

    public void recordProvision(Long provider, Long recipient, ConsentType type, Long decision, String scope) {
        jdbc.update("""
                insert into privacy_provision_events(provider_id, recipient_id, consent_type, decision_id, scope_key, provided_at)
                values (?, ?, ?, ?, ?, now())
                """, provider, recipient, type.name(), decision, scope);
    }

    public void removeProvisionHistory(Long actor) {
        jdbc.update("delete from privacy_provision_events where provider_id = ? or recipient_id = ?", actor, actor);
        jdbc.update("""
                delete from privacy_consent_history h using match_requests m
                where h.consent_type = 'CONTACT_PROVISION' and h.scope_key like cast(m.pair_ref as text) || '/%'
                  and (m.user_low_id = ? or m.user_high_id = ?)
                """, actor, actor);
    }

}
