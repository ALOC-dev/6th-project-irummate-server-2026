package com.irummate.domain.user.repository;

import com.irummate.domain.user.entity.UserDetails;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserDetailsRepository extends JpaRepository<UserDetails, Long> {
    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM user_details
                WHERE regexp_replace(phone_number, '[^0-9]', '', 'g') = :phone
                  AND user_id <> :userId
            )
            """, nativeQuery = true)
    boolean existsPhoneNumberForAnotherUser(@Param("phone") String normalizedPhone, @Param("userId") Long userId);

    // The first key reserves a namespace for phone number registration locks.
    @Query(value = """
            SELECT 1 FROM pg_advisory_xact_lock(8107, CAST(:phone AS integer))
            """, nativeQuery = true)
    int lockPhoneNumberRegistration(@Param("phone") String normalizedPhone);
}
