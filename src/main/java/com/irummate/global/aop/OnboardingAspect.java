package com.irummate.global.aop;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Aspect
@Component
@Order(80) // 기숙사 인증과 매칭 기간보다 가입 단계를 먼저 확인한다.
public class OnboardingAspect {

    @Before("@within(requirement)")
    public void checkController(RequiresOnboarding requirement) {
        check(requirement);
    }

    @Before("@annotation(requirement)")
    public void checkEndpoint(RequiresOnboarding requirement) {
        check(requirement);
    }

    private void check(RequiresOnboarding requirement) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof Long)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        // 관리자 접근 범위는 기존 SecurityConfig에서 제한한다.
        if (auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) return;
        if (!(auth.getDetails() instanceof OnboardingStage stage)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        stage.requireCompletion(requirement.allowMissingNickname());
    }
}
