package com.irummate.domain.report.controller;

import com.irummate.domain.report.dto.ReportRequestDto;
import com.irummate.domain.report.dto.ReportResponseDto;
import com.irummate.domain.report.dto.ReportsResponseDto;
import com.irummate.domain.report.dto.ReportReviewRequestDto;
import com.irummate.domain.report.entity.ReportStatus;
import com.irummate.domain.report.entity.ReportSourceType;
import com.irummate.domain.report.service.ReportService;
import com.irummate.global.response.GlobalApiResponse;
import com.irummate.global.util.HashIdsUtils;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class ReportController {
    private final ReportService reportService;
    private final HashIdsUtils hashIdsUtils;

    @PatchMapping("/api/admin/reports/{reportId}")
    public ResponseEntity<GlobalApiResponse<ReportResponseDto>> review(@AuthenticationPrincipal Long adminId, @PathVariable String reportId, @Valid @RequestBody ReportReviewRequestDto request) {
        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK, "신고 처리 완료", reportService.reviewReport(hashIdsUtils.decode(reportId), adminId, request)));
    }

    // 신고자는 JWT에서, 신고 대상은 URL의 Hashids에서 가져온다.
    @PostMapping("/api/users/{userId}/reports")
    public ResponseEntity<GlobalApiResponse<Void>> report(
            @AuthenticationPrincipal Long currentUserId,
            @PathVariable String userId,
            @Valid @RequestBody ReportRequestDto request) {
        reportService.report(currentUserId, hashIdsUtils.decode(userId), request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(GlobalApiResponse.success(HttpStatus.CREATED, "신고가 접수되었습니다.", null));
    }

    @GetMapping("/api/admin/reports")
    public ResponseEntity<GlobalApiResponse<ReportsResponseDto>> findReports(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestParam(required=false) ReportStatus status, @RequestParam(required=false) ReportSourceType sourceType, @RequestParam(required=false) String reportedUserId) {
        return ResponseEntity.ok(GlobalApiResponse.success(
                HttpStatus.OK, "신고 목록 조회 성공", reportService.findReports(page, size, status, sourceType, reportedUserId == null || reportedUserId.isBlank() ? null : hashIdsUtils.decode(reportedUserId))));
    }

    @GetMapping("/api/admin/reports/{reportId}")
    public ResponseEntity<GlobalApiResponse<ReportResponseDto>> findReport(@PathVariable String reportId) {
        return ResponseEntity.ok(GlobalApiResponse.success(
                HttpStatus.OK, "신고 상세 조회 성공", reportService.findReport(hashIdsUtils.decode(reportId))));
    }

}
