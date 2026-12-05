package com.payguard.transaction;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.payguard.transaction.TransactionController.TransactionResponse;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 테스트 자금 충전 API. local/test 프로필에서만 등록된다. */
@RestController
@Profile({ "local", "test" })
class DepositController {

	private final TransactionService service;

	DepositController(TransactionService service) {
		this.service = service;
	}

	record DepositRequest(@NotNull @Positive Long amount) {
	}

	@PostMapping("/api/accounts/{accountId}/deposits")
	@ResponseStatus(HttpStatus.CREATED)
	TransactionResponse deposit(@RequestHeader("X-User-Id") long userId, @PathVariable long accountId,
			@Valid @RequestBody DepositRequest request) {
		return TransactionResponse.from(service.deposit(userId, accountId, request.amount()));
	}
}
