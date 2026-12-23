package com.irummate.domain.recruitment.repository;

import com.irummate.domain.recruitment.entity.RecruitmentParticipantRole;
import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.RecruitmentParticipants;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface RecruitmentParticipantsRepository extends JpaRepository<RecruitmentParticipants, Long> {


    boolean existsByRecruitment_IdAndUser_Id(
            Long recruitmentId,
            Long userId
    );


    Optional<RecruitmentParticipants> findByRecruitment_IdAndUser_Id(
            Long recruitmentId,
            Long userId
    );

    List<RecruitmentParticipants> findAllByUser_IdAndStatusAndRecruitment_IdIn(
            Long userId,
            RecruitmentParticipantStatus status,
            List<Long> recruitmentIds
    );

    // 알림 발행에 필요한 참여자 ID만 한 번에 조회
    @Query("""
            select p.user.id from RecruitmentParticipants p
            where p.recruitment.id = :recruitmentId and p.status = :status
            """)
    List<Long> findJoinedUserIds(@Param("recruitmentId") Long recruitmentId,
                                @Param("status") RecruitmentParticipantStatus status);


    // 모집글과 작성자를 함께 조회한다. 총 건수를 반환하지 않으므로 count 쿼리는 실행하지 않는다.
    @EntityGraph(attributePaths = {"recruitment", "recruitment.author"})
    List<RecruitmentParticipants> findAllByUser_IdOrderByJoinedAtDescIdDesc(
            Long userId,
            Pageable pageable
    );






    // 참여자 목록. Users 엔티티를 읽지 않고 필요한 컬럼만 조회해 쿼리 1번으로 처리
    // 작성자의 참여 기록이 가장 먼저 생기므로 참여 시각 순으로 정렬하면 작성자가 맨 앞
    @Query("""
    select u.id as userId,
           u.nickname as nickname,
           case when u.status = com.irummate.domain.user.entity.UserStatus.WITHDRAWN then true else false end as withdrawn,
           u.profileImageUrl as profileImageUrl,
           p.role as role,
           p.joinedAt as joinedAt
    from RecruitmentParticipants p
    join p.user u
    where p.recruitment.id = :recruitmentId
      and p.status = :status
      and u.status <> com.irummate.domain.user.entity.UserStatus.BANNED
    order by p.joinedAt asc, p.id asc
    """)
    List<ParticipantRow> findParticipantRows(
            @Param("recruitmentId") Long recruitmentId,
            @Param("status") RecruitmentParticipantStatus status
    );

    interface ParticipantRow {
        Long getUserId();
        String getNickname();
        boolean isWithdrawn();
        String getProfileImageUrl();
        RecruitmentParticipantRole getRole();
        LocalDateTime getJoinedAt();
    }




}
