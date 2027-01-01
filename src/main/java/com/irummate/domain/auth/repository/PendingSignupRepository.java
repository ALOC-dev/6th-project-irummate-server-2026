package com.irummate.domain.auth.repository;

import com.irummate.domain.auth.entity.PendingSignup;
import com.irummate.domain.user.entity.AuthProvider;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PendingSignupRepository extends JpaRepository<PendingSignup, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PendingSignup> findByProviderAndOauthId(AuthProvider provider, String oauthId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PendingSignup> findByTokenHash(String tokenHash);

    @Query("""
            select p.id from PendingSignup p where p.expiresAt <= :now
              and (p.revocationRetryAt is null or p.revocationRetryAt <= :now)
            order by p.expiresAt, p.id
            """)
    List<Long> findExpiredIds(@Param("now") Instant now, Pageable page);

    @Query(value = """
            select * from pending_signups where id = :id and expires_at <= :now
              and (revocation_retry_at is null or revocation_retry_at <= :now)
            for update skip locked
            """, nativeQuery = true)
    Optional<PendingSignup> lockExpired(@Param("id") Long id, @Param("now") Instant now);
}
