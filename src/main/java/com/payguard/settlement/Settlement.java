package com.payguard.settlement;

import java.time.Instant;
import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/** 일일 정산 집계. 쓰기는 {@link SettlementService}의 upsert 쿼리로만 한다. */
@Entity
@Immutable
@Table(name = "settlements")
public class Settlement {

	@Id
	private Long id;

	@Column(name = "settlement_date")
	private LocalDate settlementDate;

	@Column(name = "total_count")
	private long totalCount;

	@Column(name = "total_amount")
	private long totalAmount;

	private String status;

	@Column(name = "created_at")
	private Instant createdAt;

	protected Settlement() {
	}

	public LocalDate getSettlementDate() {
		return settlementDate;
	}

	public long getTotalCount() {
		return totalCount;
	}

	public long getTotalAmount() {
		return totalAmount;
	}

	public String getStatus() {
		return status;
	}
}
