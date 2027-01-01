package com.irummate.domain.user.repository;

import com.irummate.domain.user.entity.PhoneVerification;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface PhoneVerificationRepository extends JpaRepository<PhoneVerification, Long> {
    @Override
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PhoneVerification> findById(Long userId);

    @Modifying
    @Query("delete from PhoneVerification v where v.expiresAt <= :cutoff")
    int deleteExpired(@Param("cutoff") Instant cutoff);
}
