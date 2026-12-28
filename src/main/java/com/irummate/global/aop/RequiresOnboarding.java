package com.irummate.global.aop;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 일반 회원의 필수 동의, 기본 정보, 닉네임을 확인한다. */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresOnboarding {
    // 가입 마지막 단계인 닉네임 설정과 그 이전의 인증 신청에만 사용한다.
    boolean allowMissingNickname() default false;
}
