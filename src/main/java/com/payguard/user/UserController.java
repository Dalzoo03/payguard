package com.payguard.user;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 테스트용 사용자 생성 API. */
@RestController
class UserController {

	private final UserRepository users;

	UserController(UserRepository users) {
		this.users = users;
	}

	record CreateUserRequest(@NotBlank @Email @Size(max = 100) String email, @NotBlank @Size(max = 50) String name) {
	}

	record UserResponse(Long id, String email, String name) {
	}

	@PostMapping("/api/users")
	@ResponseStatus(HttpStatus.CREATED)
	UserResponse create(@Valid @RequestBody CreateUserRequest request) {
		if (users.existsByEmail(request.email())) {
			throw duplicateEmail();
		}
		try {
			User user = users.saveAndFlush(new User(request.email(), request.name()));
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
