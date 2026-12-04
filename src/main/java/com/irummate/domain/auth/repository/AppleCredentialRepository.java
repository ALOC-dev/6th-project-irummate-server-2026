package com.irummate.domain.auth.repository;

import com.irummate.domain.auth.entity.AppleCredential;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import java.util.List;
import java.util.Optional;

public interface AppleCredentialRepository extends JpaRepository<AppleCredential, Long> {
    @Query("select c.userId from AppleCredential c where c.revocationPending = true order by c.updatedAt")
    List<Long> findPendingIds(Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AppleCredential c where c.userId = :id")
    Optional<AppleCredential> findLocked(@Param("id") Long id);
}
