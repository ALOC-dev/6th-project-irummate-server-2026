package com.irummate.domain.matching.controller;

import com.irummate.domain.matching.dto.MatchingConfigDto;
import com.irummate.domain.matching.service.MatchingConfigService;
import com.irummate.global.aop.RequiresOnboarding;
import com.irummate.global.response.GlobalApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class MatchingConfigController {

    private final MatchingConfigService matchingConfigService;

    @Autowired
    public MatchingConfigController(MatchingConfigService matchingConfigService){
        this.matchingConfigService = matchingConfigService;
    }

    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "설문 및 매칭 일정 조회 성공"),
            @ApiResponse(responseCode = "401", description = "인증이 필요합니다."),
            @ApiResponse(responseCode = "403", description = "일반 회원이나 관리자 권한이 없거나 정지 또는 탈퇴한 계정입니다."),
            @ApiResponse(responseCode = "404", description = "사용자를 찾을 수 없거나 설문 및 매칭 일정이 설정되어 있지 않습니다.")
    })
    @RequiresOnboarding
    @GetMapping("/matching/config")
    public ResponseEntity<GlobalApiResponse<MatchingConfigDto>> getMatchDate(){

        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK,
                "설문/매칭 날짜 조회 성공",
                matchingConfigService.getMatchDate()));
    }

    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "설문 및 매칭 일정 설정 성공"),
            @ApiResponse(responseCode = "400", description = "설문 시작 시각, 매칭 시작 시각, 매칭 종료 시각은 한국 시간 기준 분 단위로 입력합니다. 설문 시작 ≤ 매칭 시작 < 매칭 종료여야 합니다."),
            @ApiResponse(responseCode = "401", description = "인증이 필요합니다."),
            @ApiResponse(responseCode = "403", description = "관리자 권한이 없거나 정지 또는 탈퇴한 계정입니다."),
            @ApiResponse(responseCode = "404", description = "사용자를 찾을 수 없습니다.")
    })
    @PatchMapping("/admin/match/config")
    public ResponseEntity<GlobalApiResponse<?>> setMatchDate(@AuthenticationPrincipal Long userId,
            @Valid @RequestBody MatchingConfigDto matchingConfigDto){
        matchingConfigService.setMatchDate(matchingConfigDto.getSurveyStartDate(),
                matchingConfigDto.getMatchStartDate(),
                matchingConfigDto.getMatchEndDate());

        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK,
                "설문/매칭 날짜 설정 성공",
                null));
    }
}

