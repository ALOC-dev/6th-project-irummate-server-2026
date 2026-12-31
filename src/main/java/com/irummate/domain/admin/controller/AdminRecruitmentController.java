package com.irummate.domain.admin.controller;

import com.irummate.domain.recruitment.service.RecruitmentService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/recruitments")
public class AdminRecruitmentController {
    private final RecruitmentService recruitmentService;

    @Operation(summary = "관리자 모집글 숨김", description = "해당 모집글을 비공개로 전환하고 연결된 모집 채팅방을 닫습니다. 이미 숨겨진 글은 변경하지 않습니다.")
    @PatchMapping("/{recruitmentId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hide(@AuthenticationPrincipal Long adminId, @PathVariable UUID recruitmentId) {
        if (recruitmentService.hideByAdmin(recruitmentId)) {
            log.info("Recruitment hidden by admin. adminId={}, recruitmentId={}", adminId, recruitmentId);
        }
    }
}
