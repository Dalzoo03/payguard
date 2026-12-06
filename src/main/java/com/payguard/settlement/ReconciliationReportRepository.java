package com.payguard.settlement;

import java.time.LocalDate;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

public interface ReconciliationReportRepository extends Repository<ReconciliationReport, Long> {

	Optional<ReconciliationReport> findByReportDate(LocalDate reportDate);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	Optional<ReconciliationReport> findForUpdateByReportDate(LocalDate reportDate);
}
