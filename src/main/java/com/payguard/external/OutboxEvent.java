package com.payguard.external;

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
import org.hibernate.annotations.UpdateTimestamp;

@Entity
@Table(name = "outbox_events")
class OutboxEvent {

	enum EventType {
		EXTERNAL_TRANSFER_REQUESTED
	}

	enum Status {
		PENDING, PROCESSING, COMPLETED, MANUAL_REVIEW
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Enumerated(EnumType.STRING)
	@Column(name = "event_type", updatable = false)
	private EventType eventType;

	@Column(name = "transaction_id", updatable = false)
	private Long transactionId;

	@Enumerated(EnumType.STRING)
	private Status status;

	@Column(name = "retry_count")
	private int retryCount;

	@Column(name = "next_retry_at")
	private Instant nextRetryAt;

	@CreationTimestamp
	@Column(name = "created_at", updatable = false)
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at")
	private Instant updatedAt;

	protected OutboxEvent() {
	}

	static OutboxEvent externalTransferRequested(Long transactionId, Instant now) {
		OutboxEvent event = new OutboxEvent();
		event.eventType = EventType.EXTERNAL_TRANSFER_REQUESTED;
		event.transactionId = transactionId;
		event.status = Status.PENDING;
		event.nextRetryAt = now;
		return event;
	}

	/** 작업자가 가져간다. 작업자가 중단되면 lease가 지난 뒤 다른 작업자가 다시 가져간다. */
	void claim(Instant leaseUntil) {
		status = Status.PROCESSING;
		nextRetryAt = leaseUntil;
	}

	void complete() {
		status = Status.COMPLETED;
	}

	/** 결과 미확정. 재시도 한도를 넘으면 false를 반환하고 MANUAL_REVIEW로 바뀐다. */
	boolean scheduleRetry(Instant next, int maxAttempts) {
		retryCount++;
		if (retryCount >= maxAttempts) {
			status = Status.MANUAL_REVIEW;
			return false;
		}
		status = Status.PENDING;
		nextRetryAt = next;
		return true;
	}

	Long getId() {
		return id;
	}

	Long getTransactionId() {
		return transactionId;
	}

	Status getStatus() {
		return status;
	}

	int getRetryCount() {
		return retryCount;
	}
}
