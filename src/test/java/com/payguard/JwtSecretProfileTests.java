package com.payguard;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

class JwtSecretProfileTests {

	@Test
	void prodProfileFailsToStartWithoutJwtSecret() {
		// JWT_SECRET 환경변수가 없는 상태를 전제로 한다(로컬 기본값은 local/test 프로필에만 있다).
		assertThatThrownBy(() -> new SpringApplicationBuilder(PayguardApplication.class)
				.initializers(new com.payguard.support.ContainerDatabase())
				.profiles("prod").web(WebApplicationType.NONE).run().close())
				.hasStackTraceContaining("JWT_SECRET");
	}
}
