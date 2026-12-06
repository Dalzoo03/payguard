package com.payguard.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Authorization: Bearer 토큰에서 검증한 사용자 ID를 주입한다(long 파라미터).
 * 이 파라미터가 있는 핸들러만 인증이 필요하며, 토큰이 없거나 유효하지 않으면 401이다.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface AuthenticatedUser {
}
