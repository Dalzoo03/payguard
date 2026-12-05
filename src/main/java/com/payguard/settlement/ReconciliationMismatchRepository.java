package com.payguard.settlement;

import java.util.List;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface ReconciliationMismatchRepository extends Repository<ReconciliationMismatch, Long> {

	ReconciliationMismatch save(ReconciliationMismatch mismatch);

	List<ReconciliationMismatch> findByReportIdOrderById(Long reportId);

	@Modifying
	@Query("DELETE FROM ReconciliationMismatch m WHERE m.reportId = :reportId")
	int deleteByReportId(Long reportId);
}
