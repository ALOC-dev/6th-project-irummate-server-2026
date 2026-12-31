package com.irummate.domain.privacy.repository;

import com.irummate.domain.privacy.entity.ConsentHistory;
import com.irummate.domain.privacy.entity.ConsentType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ConsentHistoryRepository extends JpaRepository<ConsentHistory, Long> {
    @org.springframework.data.jpa.repository.Query("""
            select h from ConsentHistory h where h.userId in :users and h.scopeKey in :scopes
            and h.id = (select max(x.id) from ConsentHistory x where x.userId = h.userId
                and x.consentType = h.consentType and x.scopeKey = h.scopeKey)
            """)
    java.util.List<ConsentHistory> latest(java.util.Collection<Long> users, java.util.Collection<String> scopes);

    Optional<ConsentHistory> findFirstByUserIdAndConsentTypeAndScopeKeyOrderByIdDesc(
            Long userId, ConsentType type, String scopeKey);

    void deleteAllByUserId(Long userId);
    Optional<ConsentHistory> findFirstByUserIdAndConsentTypeOrderByIdAsc(Long userId, ConsentType consentType);
    Optional<ConsentHistory> findFirstByUserIdAndConsentTypeOrderByIdDesc(Long userId, ConsentType consentType);
}
