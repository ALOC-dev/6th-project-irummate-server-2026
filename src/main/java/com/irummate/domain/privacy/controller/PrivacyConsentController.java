package com.irummate.domain.privacy.controller;

import com.irummate.domain.privacy.dto.ConsentRequests.ChangeRequest;
import com.irummate.domain.privacy.dto.ConsentRequests.OnboardingRequest;
import com.irummate.domain.privacy.dto.ConsentsResponse;
import com.irummate.domain.privacy.entity.ConsentType;
import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.response.GlobalApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/privacy/consents")
@RequiredArgsConstructor
public class PrivacyConsentController {
    private final PrivacyConsentService service;

    @GetMapping("/me")
    public GlobalApiResponse<ConsentsResponse> findMine(@AuthenticationPrincipal Long userId,
                                                         @RequestParam(required = false) String include,
                                                         jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return GlobalApiResponse.success(HttpStatus.OK, "동의 상태 조회 성공",
                service.findMine(userId, "contact".equals(include)));
    }

    @PostMapping("/onboarding")
    public ResponseEntity<Void> submit(@AuthenticationPrincipal Long userId,
                                       @Valid @RequestBody OnboardingRequest request) {
        var profile = request.profileCollection();
        service.submitOnboarding(userId, request.termsOfService().agreed(), request.termsOfService().documentVersion(),
                profile.agreed(), profile.documentVersion(), null, null);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{type}")
    public ResponseEntity<Void> change(@AuthenticationPrincipal Long userId, @PathVariable String type,
                                       @Valid @RequestBody ChangeRequest request) {
        ConsentType consentType;
        try { consentType = ConsentType.valueOf(type); }
        catch (IllegalArgumentException e) { throw new BusinessException(ErrorCode.INVALID_CONSENT_TYPE); }
        service.change(userId, consentType, request);
        return ResponseEntity.noContent().build();
    }
}
