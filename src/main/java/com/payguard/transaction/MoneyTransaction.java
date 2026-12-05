package com.payguard.transaction;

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
@Table(name = "transactions")
public class MoneyTransaction {

	public enum Type {
		DEPOSIT, TRANSFER
	}

	public enum Status {
		COMPLETED, FAILED
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "from_account_id")
	private Long fromAccountId;

	@Column(name = "to_account_id")
	private Long toAccountId;

	private long amount;

	@Enumerated(EnumType.STRING)
	private Type type;

	@Enumerated(EnumType.STRING)
	private Status status;

	@CreationTimestamp
	@Column(name = "created_at")
	private Instant createdAt;

	protected MoneyTransaction() {
	}

	private MoneyTransaction(Type type, Long fromAccountId, Long toAccountId, long amount) {
		this.type = type;
		this.fromAccountId = fromAccountId;
		this.toAccountId = toAccountId;
		this.amount = amount;
		this.status = Status.COMPLETED;
	}

	static MoneyTransaction deposit(Long toAccountId, long amount) {
		return new MoneyTransaction(Type.DEPOSIT, null, toAccountId, amount);
	}

	static MoneyTransaction transfer(Long fromAccountId, Long toAccountId, long amount) {
		return new MoneyTransaction(Type.TRANSFER, fromAccountId, toAccountId, amount);
	}

	public Long getId() {
		return id;
	}

	public Long getFromAccountId() {
		return fromAccountId;
	}

	public Long getToAccountId() {
		return toAccountId;
	}

	public long getAmount() {
		return amount;
	}

	public Type getType() {
		return type;
	}

	public Status getStatus() {
		return status;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}
}
