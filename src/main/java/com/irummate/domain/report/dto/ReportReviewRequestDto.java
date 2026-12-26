package com.irummate.domain.report.dto;
import com.irummate.domain.report.entity.ReportStatus;
import jakarta.validation.constraints.*;
public record ReportReviewRequestDto(@NotNull(message="처리 상태를 선택해주세요.") ReportStatus status, @Size(max=500,message="관리자 메모는 500자 이하여야 합니다.") String adminNote) {}
