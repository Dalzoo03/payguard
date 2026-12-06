package com.payguard.external;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;

/** 외부 송금 거래의 수취 정보. transactions 행과 1:1이며 바뀌지 않는다. */
@Entity
@Immutable
@Table(name = "external_transfers")
class ExternalTransfer {

	@Id
	@Column(name = "transaction_id")
	private Long transactionId;

	@Column(name = "external_reference_id")
	private String externalReferenceId;

	@Column(name = "to_bank_code")
	private String toBankCode;

	@Column(name = "to_account_number")
	private String toAccountNumber;

	@CreationTimestamp
	@Column(name = "created_at")
	private Instant createdAt;

	protected ExternalTransfer() {
	}

	ExternalTransfer(Long transactionId, String externalReferenceId, String toBankCode, String toAccountNumber) {
		this.transactionId = transactionId;
		this.externalReferenceId = externalReferenceId;
		this.toBankCode = toBankCode;
		this.toAccountNumber = toAccountNumber;
	}

	Long getTransactionId() {
		return transactionId;
	}

	String getExternalReferenceId() {
		return externalReferenceId;
	}

	String getToBankCode() {
		return toBankCode;
	}

	String getToAccountNumber() {
		return toAccountNumber;
	}
}
