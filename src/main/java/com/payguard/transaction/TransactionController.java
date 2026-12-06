package com.payguard.transaction;

import com.payguard.auth.AuthenticatedUser;
import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.payguard.idempotency.IdempotencyService;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TransactionController {

	private static final int MAX_SIZE = 100;
	// offset(page * size)이 int 범위를 넘지 않도록 제한한다.
	private static final int MAX_PAGE = Integer.MAX_VALUE / MAX_SIZE;

	private final TransactionService service;
	private final IdempotencyService idempotency;

	TransactionController(TransactionService service, IdempotencyService idempotency) {
		this.service = service;
		this.idempotency = idempotency;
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

	@PostMapping("/api/transfers/internal")
	ResponseEntity<String> transfer(@AuthenticatedUser long userId,
			@RequestHeader(value = IdempotencyService.HEADER, required = false) String idempotencyKey,
			@Valid @RequestBody TransferRequest request) {
		String canonical = "POST /api/transfers/internal\n" + request.fromAccountId() + "\n" + request.toAccountId()
				+ "\n" + request.amount();
		return idempotency.execute(idempotencyKey, userId, canonical, HttpStatus.CREATED,
				() -> TransactionResponse.from(
						service.transfer(userId, request.fromAccountId(), request.toAccountId(), request.amount())));
	}

	@GetMapping("/api/accounts/{accountId}/transactions")
	List<TransactionResponse> history(@AuthenticatedUser long userId, @PathVariable long accountId,
			@RequestParam(defaultValue = "0") @Min(0) @Max(MAX_PAGE) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(MAX_SIZE) int size) {
		return service.history(userId, accountId, page, size).stream().map(TransactionResponse::from).toList();
	}
}
