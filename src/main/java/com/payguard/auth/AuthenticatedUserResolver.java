package com.payguard.auth;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 인증 정책: {@link AuthenticatedUser} 파라미터가 있는 API만 Bearer 토큰을 요구한다.
 * 공개 API는 /actuator/health, POST /api/users(회원가입), POST /api/auth/login 이고,
 * /api/admin/** 는 local/test 프로필에서만 등록되는 운영 도구라 인증 없이 둔다.
 */
@Configuration
class AuthenticatedUserResolver implements HandlerMethodArgumentResolver, WebMvcConfigurer {

	private static final String PREFIX = "Bearer ";

	private final JwtTokenProvider tokens;

	AuthenticatedUserResolver(JwtTokenProvider tokens) {
		this.tokens = tokens;
	}

	@Override
	public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
		resolvers.add(this);
	}

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		return parameter.hasParameterAnnotation(AuthenticatedUser.class);
	}

	@Override
	public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
			NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
		String header = webRequest.getHeader(HttpHeaders.AUTHORIZATION);
		if (header == null || !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
			throw unauthorized();
		}
		try {
			return tokens.verify(header.substring(PREFIX.length()).trim());
		}
		catch (JwtTokenProvider.InvalidTokenException e) {
			throw unauthorized();
		}
	}

	private static ResponseStatusException unauthorized() {
		return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "인증이 필요합니다.");
	}
}
