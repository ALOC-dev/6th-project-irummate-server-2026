package com.irummate.domain.privacy.service;

import com.irummate.domain.auth.service.AppleCredentialService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class PrivacyRecordRetentionService {
    public static final int BATCH_SIZE = 200;

    private final NamedParameterJdbcTemplate jdbc;

    @Transactional
    public int purgeBatch(LocalDateTime now) {
        jdbc.getJdbcOperations().execute("SET LOCAL lock_timeout = '1s'");
        var limits = Map.of("cutoff", now.minusDays(30), "banCutoff", now.minusDays(90), "limit", BATCH_SIZE);

        int cancellationReasons = jdbc.update("""
                WITH expired AS (
                    SELECT id FROM recruitments
                    WHERE status = 'CANCELLED' AND canceled_at <= :cutoff AND cancel_reason IS NOT NULL
                    ORDER BY canceled_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                UPDATE recruitments r SET cancel_reason = NULL FROM expired
                WHERE r.id = expired.id
                """, limits);
        int removalReasons = jdbc.update("""
                WITH expired AS (
                    SELECT id FROM recruitment_participants
                    WHERE status = 'REMOVED' AND left_at <= :cutoff AND removal_reason IS NOT NULL
                    ORDER BY left_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                UPDATE recruitment_participants p SET removal_reason = NULL FROM expired
                WHERE p.id = expired.id
                """, limits);
        int participants = jdbc.update("""
                WITH expired AS (
                    SELECT p.id FROM recruitment_participants p
                    JOIN recruitments r ON r.id = p.recruitment_id
                    WHERE (r.status = 'ENDED' AND r.completed_at <= :cutoff)
                       OR (r.status = 'CANCELLED' AND r.canceled_at <= :cutoff)
                    ORDER BY p.id LIMIT :limit FOR UPDATE OF p SKIP LOCKED
                )
                DELETE FROM recruitment_participants p USING expired WHERE p.id = expired.id
                """, limits);
        int reports = jdbc.update("""
                WITH expired AS (
                    SELECT id FROM user_reports
                    WHERE status <> 'PENDING' AND reviewed_at <= :cutoff
                    ORDER BY reviewed_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                DELETE FROM user_reports r USING expired WHERE r.id = expired.id
                """, limits);
        // 계정 정지는 관리자가 직접 해제하므로, 실제 해제 시각을 기준으로 한다.
        int bans = jdbc.update("""
                WITH expired AS (
                    SELECT id FROM user_bans WHERE lifted_at <= :banCutoff
                    ORDER BY lifted_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                DELETE FROM user_bans b USING expired WHERE b.id = expired.id
                """, limits);
        // 기존 FK와 탈퇴 상태를 보존하고, 보유 기간이 끝난 처리 시각만 제거한다.
        int withdrawalTimestamps = jdbc.update("""
                WITH expired AS (
                    SELECT id FROM users WHERE status = 'WITHDRAWN' AND withdrawn_at <= :cutoff
                    ORDER BY withdrawn_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                UPDATE users u SET withdrawn_at = NULL FROM expired WHERE u.id = expired.id
                """, limits);

        return cancellationReasons + removalReasons + participants + reports + bans + withdrawalTimestamps;
    }

    @Transactional
    public int purgeExpiredAppleFailures(Instant now) {
        jdbc.getJdbcOperations().execute("SET LOCAL lock_timeout = '1s'");
        var limits = Map.of(
                "cutoff", now.minus(AppleCredentialService.FAILED_REVOCATION_RETENTION).atOffset(ZoneOffset.UTC),
                "limit", BATCH_SIZE
        );
        int signups = jdbc.update("""
                WITH expired AS (
                    SELECT id FROM pending_signups
                    WHERE provider = 'APPLE' AND token_hash IS NULL AND revocation_failed_at <= :cutoff
                    ORDER BY revocation_failed_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                DELETE FROM pending_signups s USING expired WHERE s.id = expired.id
                """, limits);
        int credentials = jdbc.update("""
                WITH expired AS (
                    SELECT user_id FROM apple_credentials
                    WHERE revocation_pending AND revocation_failed_at <= :cutoff
                    ORDER BY revocation_failed_at, user_id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                DELETE FROM apple_credentials c USING expired WHERE c.user_id = expired.user_id
                """, limits);
        return signups + credentials;
    }
}
