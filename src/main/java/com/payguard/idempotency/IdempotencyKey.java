package com.payguard.idempotency;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.CreationTimestamp;

@Entity
@Table(name = "idempotency_keys")
class IdempotencyKey {

	/** 처리 중을 뜻하는 값. 같은 트랜잭션에서 최종 응답으로 바뀌므로 커밋된 행에는 남지 않는다. */
	static final int IN_PROGRESS = 0;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "idempotency_key", updatable = false)
	private String key;

	@Column(name = "user_id", updatable = false)
	private Long userId;

	@Column(name = "request_hash", updatable = false)
	private String requestHash;

	@Column(name = "response_status")
	private int responseStatus;

	@Column(name = "response_body", columnDefinition = "TEXT")
	private String responseBody;

	@Column(name = "expires_at")
	private Instant expiresAt;

	@CreationTimestamp
	@Column(name = "created_at", updatable = false)
	private Instant createdAt;

	protected IdempotencyKey() {
	}

	IdempotencyKey(String key, long userId, String requestHash, Instant expiresAt) {
		this.key = key;
		this.userId = userId;
		this.requestHash = requestHash;
		this.responseStatus = IN_PROGRESS;
		this.expiresAt = expiresAt;
	}

	void complete(int status, String body) {
		this.responseStatus = status;
		this.responseBody = body;
	}

	boolean matches(long userId, String requestHash) {
		return this.userId == userId && this.requestHash.equals(requestHash);
	}

	int getResponseStatus() {
		return responseStatus;
	}

	String getResponseBody() {
		return responseBody;
	}
}
