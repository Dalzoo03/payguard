package com.payguard.settlement;

import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** 일자별 대사 리포트. 행 생성은 {@link ReconciliationService}의 INSERT IGNORE로 한다. */
@Entity
@Table(name = "reconciliation_reports")
public class ReconciliationReport {

	@Id
	private Long id;

	@Column(name = "report_date", updatable = false)
	private LocalDate reportDate;

	@Column(name = "mismatch_count")
	private long mismatchCount;

	private String status;

	protected ReconciliationReport() {
	}

	void complete(long mismatchCount) {
		this.mismatchCount = mismatchCount;
		this.status = "COMPLETED";
	}

	public Long getId() {
		return id;
	}

	public LocalDate getReportDate() {
		return reportDate;
	}

	public long getMismatchCount() {
		return mismatchCount;
	}

	public String getStatus() {
		return status;
	}
}
