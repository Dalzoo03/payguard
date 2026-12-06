package com.payguard.transaction;

import java.time.Instant;

record TransactionResponse(Long id, MoneyTransaction.Type type, MoneyTransaction.Status status,
		Long fromAccountId, Long toAccountId, long amount, Instant createdAt) {

	static TransactionResponse from(MoneyTransaction t) {
		return new TransactionResponse(t.getId(), t.getType(), t.getStatus(), t.getFromAccountId(),
				t.getToAccountId(), t.getAmount(), t.getCreatedAt());
	}
}
