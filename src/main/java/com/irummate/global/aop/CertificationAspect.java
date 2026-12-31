package com.irummate.global.aop;

import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.util.SemesterUtils;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

@Aspect
@Component
@RequiredArgsConstructor
@Order(90) // 매칭 기간 검사(ValidationAspect)보다 먼저 인증 상태를 안내한다.
public class CertificationAspect {
    @org.springframework.beans.factory.annotation.Autowired
    private com.irummate.domain.privacy.service.PrivacyConsentService consentService;

    private final CertificationRepository certificationRepository;
    private final Clock clock;

    @Before("@annotation(com.irummate.global.aop.RequiresCertification)")
    public void checkCertification() {
        Long userId = ValidationAspect.extractUserId();
        Clock snapshot = Clock.fixed(clock.instant(), clock.getZone());
        if (!certificationRepository.existsApprovedCertification(
                userId, SemesterUtils.currentSemester(snapshot), LocalDateTime.now(snapshot))) {
            throw new BusinessException(ErrorCode.CERTIFICATION_REQUIRED);
        }
        consentService.require(userId, com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION);
    }
}
