package com.payguard;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;

/** 테스트 사용자를 실제 API로 가입·로그인시키고 발급받은 Access Token을 사용자 ID별로 보관한다. */
final class TestAuth {

	static final String PASSWORD = "test-password-1";
	private static final Map<Long, String> TOKENS = new ConcurrentHashMap<>();

	private TestAuth() {
	}

	static long register(MockMvc mvc) throws Exception {
		String email = UUID.randomUUID() + "@test.local";
		MockHttpServletResponse created = mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"name\":\"t\",\"password\":\"" + PASSWORD + "\"}"))
				.andReturn().getResponse();
		if (created.getStatus() != 201) {
			throw new IllegalStateException("회원가입 실패: " + created.getStatus());
		}
		long id = ((Number) JsonPath.read(created.getContentAsString(), "$.id")).longValue();
		TOKENS.put(id, login(mvc, email, PASSWORD));
		return id;
	}

	static String login(MockMvc mvc, String email, String password) throws Exception {
		MockHttpServletResponse res = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andReturn().getResponse();
		if (res.getStatus() != 200) {
			throw new IllegalStateException("로그인 실패: " + res.getStatus());
		}
		return JsonPath.read(res.getContentAsString(), "$.accessToken");
	}

	static String bearer(long userId) {
		String token = TOKENS.get(userId);
		if (token == null) {
			throw new IllegalStateException("토큰이 없는 사용자입니다: " + userId);
		}
		return "Bearer " + token;
	}
}
