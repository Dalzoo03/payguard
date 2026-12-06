package com.payguard.transaction;

import com.payguard.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.payguard.transaction.TransactionController.TransactionResponse;

import org.springframework.context.annotation.Profile;
import com.payguard.idempotency.IdempotencyService;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 테스트 자금 충전 API. local/test 프로필에서만 등록된다. */
@RestController
@Profile({ "local", "test" })
class DepositController {

	private final TransactionService service;
	private final IdempotencyService idempotency;

	DepositController(TransactionService service, IdempotencyService idempotency) {
		this.service = service;
		this.idempotency = idempotency;
	}

	record DepositRequest(@NotNull @Positive Long amount) {
	}

	@PostMapping("/api/accounts/{accountId}/deposits")
	ResponseEntity<String> deposit(@AuthenticatedUser long userId,
			@RequestHeader(value = IdempotencyService.HEADER, required = false) String idempotencyKey,
			@PathVariable long accountId, @Valid @RequestBody DepositRequest request) {
		String canonical = "POST /api/accounts/" + accountId + "/deposits\n" + request.amount();
		return idempotency.execute(idempotencyKey, userId, canonical, HttpStatus.CREATED,
				() -> TransactionResponse.from(service.deposit(userId, accountId, request.amount())));
	}
}
