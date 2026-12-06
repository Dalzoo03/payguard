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

/** status만 바뀐다. 외부 송금은 PENDING_EXTERNAL에서 COMPLETED·FAILED·MANUAL_REVIEW 중 하나로 한 번 전이한다. */
@Entity
@Table(name = "transactions")
public class MoneyTransaction {

	public enum Type {
		DEPOSIT, TRANSFER, EXTERNAL_TRANSFER
	}

	public enum Status {
		COMPLETED, FAILED, PENDING_EXTERNAL, MANUAL_REVIEW
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "from_account_id", updatable = false)
	private Long fromAccountId;

	@Column(name = "to_account_id", updatable = false)
	private Long toAccountId;

	@Column(updatable = false)
	private long amount;

	@Enumerated(EnumType.STRING)
	@Column(updatable = false)
	private Type type;

	@Enumerated(EnumType.STRING)
	private Status status;

	@CreationTimestamp
	@Column(name = "created_at", updatable = false)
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

	public static MoneyTransaction externalTransfer(Long fromAccountId, long amount) {
		MoneyTransaction tx = new MoneyTransaction(Type.EXTERNAL_TRANSFER, fromAccountId, null, amount);
		tx.status = Status.PENDING_EXTERNAL;
		return tx;
	}

	public void completeExternal() {
		transitionFromPendingExternal(Status.COMPLETED);
	}

	public void failExternal() {
		transitionFromPendingExternal(Status.FAILED);
	}

	public void markManualReview() {
		transitionFromPendingExternal(Status.MANUAL_REVIEW);
	}

	private void transitionFromPendingExternal(Status next) {
		if (status != Status.PENDING_EXTERNAL) {
			throw new IllegalStateException("결과 확인 중인 외부 송금만 상태를 바꿀 수 있습니다: " + status);
		}
		status = next;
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
