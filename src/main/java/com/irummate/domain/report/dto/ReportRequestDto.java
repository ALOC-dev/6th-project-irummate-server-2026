package com.irummate.domain.report.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 신고자 ID는 JWT에서, 신고 대상 ID는 URL에서 받는다.
public record ReportRequestDto(
        @NotBlank(message = "신고 발생 위치를 선택해주세요.")
        @Pattern(regexp = "^[A-Z0-9_]{1,30}$", message = "신고 발생 위치는 1~30자의 영문 대문자, 숫자, 밑줄(_)만 가능합니다.")
        String sourceType,
        @Size(max=64, message="신고 대상 식별자는 64자 이하여야 합니다.") String sourceId,

        @NotBlank(message = "신고 사유를 입력해주세요.")
        @Size(max = 2000, message = "신고 사유는 2000자 이하여야 합니다.")
        String reason
) { }
