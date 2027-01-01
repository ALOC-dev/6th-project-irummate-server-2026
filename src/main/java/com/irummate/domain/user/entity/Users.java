package com.irummate.domain.user.entity;

import com.irummate.domain.survey.entity.UserPreferences;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

@Entity
@Table(
        name = "users",
        indexes = @Index(
                name = "idx_users_role_status_created_at",
                columnList = "role, status, created_at"
        ),
        uniqueConstraints = @UniqueConstraint(
                name = "uk_users_provider_oauth_id",
                columnNames = {"provider", "oauth_id"}
        )
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Users {
    public static final String AGE_DOCUMENT_VERSION = "1.0";

    // 사용자 식별자
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 외부 공개용 식별자. 최초 저장 시 발급하고 변경하지 않음
    @Column(name = "public_id", nullable = false, unique = true, updatable = false)
    @ColumnDefault("gen_random_uuid()")
    private UUID publicId;

    // OAuth 제공자 (KAKAO, APPLE 등)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AuthProvider provider = AuthProvider.KAKAO;

    // OAuth 제공자에서 발급한 사용자 식별자
    @Column(name = "oauth_id", nullable = false)
    private String oauthId;

    // 사용자 이메일
    @Column
    private String email;

    // 서비스에서 사용하는 사용자 닉네임
    @Column(nullable = true)
    private String nickname;

    // 사용자 프로필 이미지 주소
    private String profileImageUrl;

    // 사용자의 서비스 권한
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserRole role = UserRole.USER;

    // 사용자의 계정 상태
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserStatus status = UserStatus.ACTIVE;

    // 사용자 계정 생성 시각
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    // 사용자 정보의 마지막 수정 시각
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    // 사용자 회원 탈퇴 시각
    @Column(name = "withdrawn_at")
    private LocalDateTime withdrawnAt;

    // 사용자의 추가 신원 정보
    @OneToOne(mappedBy = "user", fetch = FetchType.LAZY)
    @JoinColumn(name = "userDetails")
    private UserDetails userDetails;

    // 사용자의 생활 습관 및 매칭 선호 정보
    @OneToOne(mappedBy = "user", fetch = FetchType.LAZY)
    private UserPreferences userPreferences;

    @PrePersist
    protected void onCreate() {
        if (this.publicId == null) {
            this.publicId = UUID.randomUUID();
        }
        this.createdAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        this.updatedAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }

    @Builder
    public Users(AuthProvider provider, String oauthId, String email, String nickname, String profileImageUrl) {
        this.provider = provider != null ? provider : AuthProvider.KAKAO;
        this.oauthId = oauthId;
        this.email = email;
        this.nickname = nickname;
        this.profileImageUrl = profileImageUrl;
        this.role = UserRole.USER;
        this.status = UserStatus.ACTIVE;
    }

    @Column(name = "age_confirmed_at")
    private java.time.Instant ageConfirmedAt;

    @Column(name = "age_document_version", length = 20)
    private String ageDocumentVersion;

    public void confirmAge(boolean confirmed, String version) {
        if (!confirmed) throw new BusinessException(ErrorCode.AGE_CONFIRMATION_REQUIRED);
        if (!AGE_DOCUMENT_VERSION.equals(version)) throw new BusinessException(ErrorCode.CONSENT_VERSION_CONFLICT);
        if (!hasAgeConfirmation()) {
            ageConfirmedAt = java.time.Instant.now();
            ageDocumentVersion = version;
        }
    }

    public boolean hasAgeConfirmation() {
        return ageConfirmedAt != null && AGE_DOCUMENT_VERSION.equals(ageDocumentVersion);
    }

    public void ban() {
        this.status = UserStatus.BANNED;
    }

    public void unban() {
        this.status = UserStatus.ACTIVE;
    }

    public boolean isWithdrawn() {
        return status == UserStatus.WITHDRAWN;
    }

    public void withdraw() {
        this.status = UserStatus.WITHDRAWN;
        this.withdrawnAt = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        this.oauthId = "withdrawn_" + UUID.randomUUID();
        this.nickname = null;
        this.ageConfirmedAt = null;
        this.ageDocumentVersion = null;
        this.email = null;
        this.profileImageUrl = null;
    }

    public boolean isAdmin() {
        return this.role == UserRole.ADMIN;
    }

    public void updateProfile(String nickname, String profileImageUrl) {
        if (nickname != null) {
            if (this.nickname != null) {
                throw new com.irummate.global.exception.BusinessException(
                        com.irummate.global.exception.ErrorCode.NICKNAME_ALREADY_SET);
            }
            this.nickname = nickname;
        }
        if (profileImageUrl != null) {
            this.profileImageUrl = profileImageUrl;
        }
    }
}
