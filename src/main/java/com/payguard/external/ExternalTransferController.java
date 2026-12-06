package com.payguard.external;

import com.payguard.auth.AuthenticatedUser;
import java.time.Instant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import com.payguard.idempotency.IdempotencyService;
import com.payguard.transaction.MoneyTransaction;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ExternalTransferController {

	private final ExternalTransferService service;
	private final IdempotencyService idempotency;

	ExternalTransferController(ExternalTransferService service, IdempotencyService idempotency) {
		this.service = service;
		this.idempotency = idempotency;
	}

	record ExternalTransferRequest(@NotNull Long fromAccountId,
			@NotNull @Pattern(regexp = "\\d{3}") String toBankCode,
			@NotNull @Pattern(regexp = "\\d{6,20}") String toAccountNumber,
			@NotNull @Positive Long amount) {
	}

	/** 접수 시점의 응답. 최종 결과는 거래내역 조회의 status로 확인한다. */
	record ExternalTransferResponse(Long id, MoneyTransaction.Status status, String externalReferenceId,
			Long fromAccountId, long amount, Instant createdAt) {
	}

	/** 자금을 예약하고 접수만 한다(202). 같은 Idempotency-Key 재요청은 저장된 접수 응답을 그대로 돌려준다. */
	@PostMapping("/api/transfers/external")
	ResponseEntity<String> transfer(@AuthenticatedUser long userId,
			@RequestHeader(value = IdempotencyService.HEADER, required = false) String idempotencyKey,
			@Valid @RequestBody ExternalTransferRequest request) {
		String canonical = "POST /api/transfers/external\n" + request.fromAccountId() + "\n" + request.toBankCode()
				+ "\n" + request.toAccountNumber() + "\n" + request.amount();
		return idempotency.execute(idempotencyKey, userId, canonical, HttpStatus.ACCEPTED, () -> {
			ExternalTransferService.Requested r = service.request(userId, request.fromAccountId(),
					request.toBankCode(), request.toAccountNumber(), request.amount());
			MoneyTransaction tx = r.transaction();
			return new ExternalTransferResponse(tx.getId(), tx.getStatus(), r.external().getExternalReferenceId(),
					tx.getFromAccountId(), tx.getAmount(), tx.getCreatedAt());
		});
	}
}
