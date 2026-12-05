package com.payguard.ledger;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "ledger_entries")
public class LedgerEntry {

	public enum AccountCode {
		USER_ACCOUNT, SYSTEM_FUNDING, EXTERNAL_CLEARING
	}

	public enum EntryType {
		DEBIT, CREDIT
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "transaction_id")
	private Long transactionId;

	@Column(name = "account_id")
	private Long accountId;

	@Enumerated(EnumType.STRING)
	@Column(name = "account_code")
	private AccountCode accountCode;

	@Enumerated(EnumType.STRING)
	@Column(name = "entry_type")
	private EntryType entryType;

	private long amount;

	@CreationTimestamp
	@Column(name = "created_at")
	private Instant createdAt;

	protected LedgerEntry() {
	}

	private LedgerEntry(Long transactionId, Long accountId, AccountCode accountCode, EntryType entryType, long amount) {
		this.transactionId = transactionId;
		this.accountId = accountId;
		this.accountCode = accountCode;
		this.entryType = entryType;
		this.amount = amount;
	}

	public static LedgerEntry systemFundingDebit(Long transactionId, long amount) {
		return new LedgerEntry(transactionId, null, AccountCode.SYSTEM_FUNDING, EntryType.DEBIT, amount);
	}

	public static LedgerEntry externalClearingCredit(Long transactionId, long amount) {
		return new LedgerEntry(transactionId, null, AccountCode.EXTERNAL_CLEARING, EntryType.CREDIT, amount);
	}

	public static LedgerEntry debit(Long transactionId, Long accountId, long amount) {
		return new LedgerEntry(transactionId, accountId, AccountCode.USER_ACCOUNT, EntryType.DEBIT, amount);
	}

	public static LedgerEntry credit(Long transactionId, Long accountId, long amount) {
		return new LedgerEntry(transactionId, accountId, AccountCode.USER_ACCOUNT, EntryType.CREDIT, amount);
	}
}
