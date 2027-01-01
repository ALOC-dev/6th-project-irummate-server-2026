package com.irummate.domain.auth.repository;

import com.irummate.domain.auth.entity.LoginSession;
import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.privacy.entity.ConsentChoice;
import com.irummate.domain.privacy.entity.ConsentType;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LoginSessionRepository extends JpaRepository<LoginSession, UUID> {

    // 기존 회원의 미완료 단계도 HTTP와 STOMP에서 세션 조회 한 번으로 판정한다.
    String ONBOARDING_FIELDS = """
                   account.ageConfirmedAt as ageConfirmedAt, account.ageDocumentVersion as ageVersion,
                   account.nickname as nickname, details.userId as detailsId,
                   pc.profileCollection.status as profileStatus, pc.profileCollection.documentVersion as profileVersion,
                   pc.termsOfService.status as termsStatus, pc.termsOfService.documentVersion as termsVersion
            """;
    String ONBOARDING_JOINS = """
              left join account.userDetails details
              left join PrivacyConsents pc on pc.userId = account.id
            """;

    @Query("""
            select account.id as userId, account.role as role, account.status as status,
                   session.expiresAt as expiresAt, session.revokedAt as revokedAt,
            """ + ONBOARDING_FIELDS + """
              from LoginSession session join session.user account
            """ + ONBOARDING_JOINS + """
             where session.id = :id
            """)
    Optional<SessionAuthentication> findAuthenticationById(@Param("id") UUID id);

    @Query("""
            SELECT session.id as sessionId, account.id as userId,
            """ + ONBOARDING_FIELDS + """
            FROM ChatRoomMember membership
            JOIN membership.user account
            JOIN LoginSession session ON session.user = account
            """ + ONBOARDING_JOINS + """
            WHERE membership.room.id = :roomId AND membership.leftAt IS NULL
              AND account.role = com.irummate.domain.user.entity.UserRole.USER
              AND account.status = com.irummate.domain.user.entity.UserStatus.ACTIVE
              AND session.id IN :sessionIds AND session.revokedAt IS NULL AND session.expiresAt > :now
            """)
    List<ChatSession> findActiveChatSessions(@Param("roomId") Long roomId, @Param("sessionIds") List<UUID> sessionIds,
                                             @Param("now") LocalDateTime now);

    interface OnboardingInfo {
        java.time.Instant getAgeConfirmedAt();
        String getAgeVersion();
        Long getDetailsId();
        String getNickname();
        ConsentChoice.Status getProfileStatus();
        String getProfileVersion();
        ConsentChoice.Status getTermsStatus();
        String getTermsVersion();

        default OnboardingStage onboardingStage() {
            if (getAgeConfirmedAt() == null || !Users.AGE_DOCUMENT_VERSION.equals(getAgeVersion())) return OnboardingStage.AGE_CONFIRMATION;
            if (!ConsentType.PROFILE_COLLECTION.isCurrentAgreement(getProfileStatus(), getProfileVersion()))
                return OnboardingStage.PROFILE_CONSENT;
            if (!ConsentType.TERMS_OF_SERVICE.isCurrentAgreement(getTermsStatus(), getTermsVersion()))
                return OnboardingStage.TERMS_CONSENT;
            if (getDetailsId() == null) return OnboardingStage.DETAILS;
            if (getNickname() == null || getNickname().isBlank()) return OnboardingStage.NICKNAME;
            return OnboardingStage.COMPLETE;
        }
    }

    interface ChatSession extends OnboardingInfo {
        UUID getSessionId();
        Long getUserId();
    }

    interface SessionAuthentication extends OnboardingInfo {
        Long getUserId();
        UserRole getRole();
        UserStatus getStatus();
        LocalDateTime getExpiresAt();
        LocalDateTime getRevokedAt();
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<LoginSession> findByRefreshTokenHash(String refreshTokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select session from LoginSession session where session.refreshTokenHash = :hash or session.previousRefreshTokenHash = :hash")
    Optional<LoginSession> findForLogoutByRefreshTokenHash(@Param("hash") String hash);

    @Modifying(flushAutomatically = true)
    @Query("""
            update LoginSession session
               set session.revokedAt = :revokedAt
             where session.user.id = :userId
               and session.revokedAt is null
            """)
    int revokeAllByUserId(@Param("userId") Long userId, @Param("revokedAt") LocalDateTime revokedAt);
}
