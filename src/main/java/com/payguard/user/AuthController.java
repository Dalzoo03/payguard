package com.payguard.user;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import com.payguard.auth.JwtTokenProvider;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class AuthController {

	private final UserRepository users;
	private final PasswordEncoder passwords;
	private final JwtTokenProvider tokens;
	// 없는 이메일도 같은 비용의 해시 비교를 거쳐 응답 시간으로 가입 여부가 드러나지 않게 한다.
	private final String dummyHash;

	AuthController(UserRepository users, PasswordEncoder passwords, JwtTokenProvider tokens) {
		this.users = users;
		this.passwords = passwords;
		this.tokens = tokens;
		this.dummyHash = passwords.encode("dummy-password-for-timing");
	}

	record LoginRequest(@NotBlank @Size(max = 100) String email, @NotBlank @Size(max = 72) String password) {
	}

	record TokenResponse(String accessToken, String tokenType, long expiresIn) {
	}

	@PostMapping("/api/auth/login")
	TokenResponse login(@Valid @RequestBody LoginRequest request) {
		User user = users.findByEmail(request.email()).orElse(null);
		boolean matches = passwords.matches(request.password(), user == null ? dummyHash : user.getPasswordHash());
		if (user == null || !matches) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다.");
		}
		return new TokenResponse(tokens.issue(user.getId()), "Bearer", tokens.expiresInSeconds());
	}
}
