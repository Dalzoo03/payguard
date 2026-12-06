package com.payguard.user;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.dao.DataIntegrityViolationException;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 회원가입 API. 비밀번호는 BCrypt 해시로만 저장한다. */
@RestController
class UserController {

	// BCrypt는 72바이트까지만 반영하므로 그보다 긴 비밀번호는 거부한다.
	private static final int MAX_PASSWORD_BYTES = 72;

	private final UserRepository users;
	private final PasswordEncoder passwords;

	UserController(UserRepository users, PasswordEncoder passwords) {
		this.users = users;
		this.passwords = passwords;
	}

	record CreateUserRequest(@NotBlank @Email @Size(max = 100) String email, @NotBlank @Size(max = 50) String name,
			@NotBlank @Size(min = 8, max = 72) String password) {
	}

	record UserResponse(Long id, String email, String name) {
	}

	@PostMapping("/api/users")
	@ResponseStatus(HttpStatus.CREATED)
	UserResponse create(@Valid @RequestBody CreateUserRequest request) {
		if (request.password().getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "비밀번호는 72바이트 이하여야 합니다.");
		}
		if (users.existsByEmail(request.email())) {
			throw duplicateEmail();
		}
		try {
			User user = users.saveAndFlush(new User(request.email(), request.name(), passwords.encode(request.password())));
			return new UserResponse(user.getId(), user.getEmail(), user.getName());
		}
		catch (DataIntegrityViolationException e) {
			throw duplicateEmail();
		}
	}

	private static ResponseStatusException duplicateEmail() {
		return new ResponseStatusException(HttpStatus.CONFLICT, "이미 등록된 이메일입니다.");
	}
}
