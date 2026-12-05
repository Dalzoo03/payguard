package com.payguard.transaction;

import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TransactionController {

	private final TransactionService service;

	TransactionController(TransactionService service) {
		this.service = service;
	}

	record DepositRequest(@NotNull @Positive Long amount) {
	}

	record TransferRequest(@NotNull Long fromAccountId, @NotNull Long toAccountId, @NotNull @Positive Long amount) {
	}

	record TransactionResponse(Long id, MoneyTransaction.Type type, MoneyTransaction.Status status,
			Long fromAccountId, Long toAccountId, long amount, Instant createdAt) {

		static TransactionResponse from(MoneyTransaction t) {
			return new TransactionResponse(t.getId(), t.getType(), t.getStatus(), t.getFromAccountId(),
					t.getToAccountId(), t.getAmount(), t.getCreatedAt());
		}
	}

	@PostMapping("/api/accounts/{accountId}/deposits")
	@ResponseStatus(HttpStatus.CREATED)
	TransactionResponse deposit(@RequestHeader("X-User-Id") long userId, @PathVariable long accountId,
			@Valid @RequestBody DepositRequest request) {
		return TransactionResponse.from(service.deposit(userId, accountId, request.amount()));
	}

	@PostMapping("/api/transfers/internal")
	@ResponseStatus(HttpStatus.CREATED)
	TransactionResponse transfer(@RequestHeader("X-User-Id") long userId, @Valid @RequestBody TransferRequest request) {
		return TransactionResponse
				.from(service.transfer(userId, request.fromAccountId(), request.toAccountId(), request.amount()));
	}

	@GetMapping("/api/accounts/{accountId}/transactions")
	List<TransactionResponse> history(@RequestHeader("X-User-Id") long userId, @PathVariable long accountId) {
		return service.history(userId, accountId).stream().map(TransactionResponse::from).toList();
	}
}
