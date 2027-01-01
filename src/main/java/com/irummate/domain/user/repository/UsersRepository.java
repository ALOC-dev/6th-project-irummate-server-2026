package com.irummate.domain.user.repository;

import com.irummate.domain.user.entity.AuthProvider;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;
import org.springframework.data.domain.Pageable;

@Repository
public interface UsersRepository extends JpaRepository<Users, Long> {
    @Query("select u.id from Users u where u.status = com.irummate.domain.user.entity.UserStatus.ACTIVE and u.role = com.irummate.domain.user.entity.UserRole.USER and u.createdAt <= :cutoff and not exists (select 1 from UserDetails d where d.userId = u.id) order by u.id asc")
    List<Long> findIncompleteAccountIds(@Param("cutoff") LocalDateTime cutoff, Pageable pageable);
    @Query(value = """
            SELECT EXISTS (SELECT 1 FROM users
                WHERE status <> 'WITHDRAWN'
                  AND lower(btrim(nickname)) = lower(btrim(:nickname))
                  AND id <> :excludedId)
            """, nativeQuery = true)
    boolean isNicknameTaken(@Param("nickname") String nickname, @Param("excludedId") Long excludedId);

    public Optional<Users> findByOauthId(String oauthId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Users> findByProviderAndOauthId(AuthProvider provider, String oauthId);
    boolean existsByProviderAndOauthId(AuthProvider provider, String oauthId);
    public Optional<Users> findById(Long userId);

    // 인증 기록이 아직 없어도 같은 사용자의 동시 생성을 직렬화
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM Users u WHERE u.id = :userId")
    Optional<Users> findByIdForUpdate(@Param("userId") Long userId);


    // match에서 여러 user와 설문을 동시에 가져오기 위한 query
    @Query("""
    SELECT DISTINCT u
    FROM Users u
    JOIN FETCH u.userPreferences
    LEFT JOIN FETCH u.userDetails
    WHERE u.id IN :userIds
    """)
    List<Users> findAllByIdsWithPreferences(
            @Param("userIds") List<Long> userIds
    );



    @Query("""
            SELECT u
            FROM Users u
            LEFT JOIN FETCH u.userDetails
            LEFT JOIN FETCH u.userPreferences
            WHERE u.role = :role
              AND u.status = :status
            ORDER BY u.createdAt DESC
            """)
    List<Users> findAllByRoleAndStatusWithDetails(@Param("role") UserRole role, @Param("status") UserStatus status);
}
