package com.irummate.domain.recruitment.dto;

import com.irummate.domain.recruitment.entity.RecruitmentStatus;
import com.irummate.domain.recruitment.entity.Recruitments;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Builder
public class RecruitmentCreateResponseDto {

    private final UUID recruitmentId;
    private final RecruitmentStatus status;
    private final LocalDateTime createdAt;

    // 쉬운 변환을 위한 함수
    public static RecruitmentCreateResponseDto from(Recruitments recruitment) {
        return RecruitmentCreateResponseDto.builder()
                .recruitmentId(recruitment.getPublicId())
                .status(recruitment.getStatus())
                .createdAt(recruitment.getCreatedAt())
                .build();
    }
}
