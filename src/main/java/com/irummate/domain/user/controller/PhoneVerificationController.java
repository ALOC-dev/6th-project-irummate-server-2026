package com.irummate.domain.user.controller;

import com.irummate.domain.user.service.PhoneVerificationService;
import com.irummate.domain.user.service.PhoneVerificationService.Challenge;
import com.irummate.domain.user.service.PhoneVerificationService.Status;
import com.irummate.global.response.GlobalApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/users/phone-verifications")
public class PhoneVerificationController {
    private final PhoneVerificationService service;

    @PostMapping
    public ResponseEntity<GlobalApiResponse<Challenge>> start(
            @AuthenticationPrincipal Long userId, @Valid @RequestBody StartRequest request) {
        return ResponseEntity.ok(GlobalApiResponse.success(
                HttpStatus.OK, "전화번호 인증 요청", service.start(userId, request.phoneNumber())));
    }

    @PostMapping("/{verificationId}/confirm")
    public ResponseEntity<GlobalApiResponse<ConfirmResponse>> confirm(
            @AuthenticationPrincipal Long userId, @PathVariable UUID verificationId) {
        return ResponseEntity.ok(GlobalApiResponse.success(
                HttpStatus.OK, "전화번호 인증 상태", new ConfirmResponse(service.confirm(userId, verificationId))));
    }

    public record StartRequest(
            @NotBlank @Pattern(regexp = "010(?:[0-9]{8}|-[0-9]{4}-[0-9]{4})") String phoneNumber) {}

    public record ConfirmResponse(Status status) {}
}
