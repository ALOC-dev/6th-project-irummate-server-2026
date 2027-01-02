package com.irummate.domain.chatbot.controller;

import com.irummate.global.logging.RequestLog;
import com.irummate.domain.chatbot.dto.FaqChatRequest;
import com.irummate.domain.chatbot.dto.FaqChatResponse;
import com.irummate.domain.chatbot.service.FaqLimitException;
import com.irummate.domain.chatbot.service.FaqQuestionService;
import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.global.aop.RequiresOnboarding;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.response.GlobalApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiresOnboarding
@RequestMapping("/api/chatbot")
@RequiredArgsConstructor
public class FaqChatController {
    private final FaqQuestionService questions;
    private final PrivacyConsentService privacyConsentService;

    @PostMapping(path = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<GlobalApiResponse<FaqChatResponse>> ask(@AuthenticationPrincipal Long userId,
                                                                  @Valid @RequestBody FaqChatRequest request) {
        privacyConsentService.requireFaqTransferConsent(userId);
        String answer = questions.ask(userId, request.question());
        return ResponseEntity.ok(GlobalApiResponse.success(HttpStatus.OK, "FAQ 답변 조회 성공", new FaqChatResponse(answer)));
    }

    @ExceptionHandler(FaqLimitException.class)
    public ResponseEntity<GlobalApiResponse<Void>> handleLimit(FaqLimitException exception) {
        ErrorCode error = exception.getErrorCode();
        RequestLog.error(error);
        return ResponseEntity.status(error.getHttpStatus())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(exception.getRetryAfterSeconds()))
                .body(GlobalApiResponse.error(error, error.getMessage(), null));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<GlobalApiResponse<Void>> handleInvalidBody() {
        ErrorCode error = ErrorCode.INVALID_INPUT;
        RequestLog.error(error);
        return ResponseEntity.status(error.getHttpStatus())
                .body(GlobalApiResponse.error(error, error.getMessage(), null));
    }
}
