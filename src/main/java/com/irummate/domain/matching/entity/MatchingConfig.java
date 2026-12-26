package com.irummate.domain.matching.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Entity
@EntityListeners(AuditingEntityListener.class)
@Getter
@Table(name = "matching_config")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MatchingConfig {

    public static final Long SINGLETON_ID = 1L;

    @Id
    @Column(name = "config_id")
    private Long id = SINGLETON_ID;

    @Column(name = "survey_start_date", nullable = false)
    private LocalDateTime surveyStartDate;

    @Column(name = "match_start_date", nullable = false)
    private LocalDateTime matchStartDate;

    @Column(name = "match_end_date", nullable = false)
    private LocalDateTime matchEndDate;

    // 생성/수정 시 Clock 기준으로 자동 기록(JpaAuditingConfig)
    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private  LocalDateTime updatedAt;

    public MatchingConfig(LocalDateTime surveyStartDate,
                          LocalDateTime matchStartDate,
                          LocalDateTime matchEndDate){
        this.id = SINGLETON_ID;
        this.surveyStartDate = surveyStartDate;
        this.matchStartDate = matchStartDate;
        this.matchEndDate = matchEndDate;
    }

    public void updateSurveyStartDate(LocalDateTime surveyStartDate) { this.surveyStartDate = surveyStartDate; }

    public void updateMatchStartDate(LocalDateTime matchStartDate) {
        this.matchStartDate = matchStartDate;
    }

    public void updateMatchEndDate(LocalDateTime matchEndDate){
        this.matchEndDate = matchEndDate;
    }

}
