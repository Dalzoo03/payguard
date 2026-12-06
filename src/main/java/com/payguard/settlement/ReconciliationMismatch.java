package com.payguard.settlement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 대사에서 찾은 불일치 1건. expected는 기준값(원장·은행), actual은 비교 대상(잔액·내부 상태)이다. */
@Entity
@Table(name = "reconciliation_mismatches")
public class ReconciliationMismatch {

	public enum Type {
		LEDGER_IMBALANCE, BALANCE_MISMATCH, EXTERNAL_MISMATCH
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "report_id")
	private Long reportId;

	@Enumerated(EnumType.STRING)
	@Column(name = "mismatch_type")
	private Type type;

	@Column(name = "transaction_id")
	private Long transactionId;

	@Column(name = "account_id")
	private Long accountId;

	@Column(name = "external_reference_id")
	private String externalReferenceId;

	@Column(name = "expected_value")
	private String expectedValue;

	@Column(name = "actual_value")
	private String actualValue;

	protected ReconciliationMismatch() {
	}

	ReconciliationMismatch(Type type, Long transactionId, Long accountId, String externalReferenceId,
			String expectedValue, String actualValue) {
		this.type = type;
		this.transactionId = transactionId;
		this.accountId = accountId;
		this.externalReferenceId = externalReferenceId;
		this.expectedValue = expectedValue;
		this.actualValue = actualValue;
	}

	void attachTo(Long reportId) {
		this.reportId = reportId;
	}

	public Type getType() {
		return type;
	}

	public Long getTransactionId() {
		return transactionId;
	}

	public Long getAccountId() {
		return accountId;
	}

	public String getExternalReferenceId() {
		return externalReferenceId;
	}

	public String getExpectedValue() {
		return expectedValue;
	}

	public String getActualValue() {
		return actualValue;
	}
}
