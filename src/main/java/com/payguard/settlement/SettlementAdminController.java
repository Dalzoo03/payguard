package com.payguard.settlement;

import java.time.LocalDate;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 정산·대사 수동 실행 API. 관리자 인증이 아직 없으므로 local/test 프로필에서만 등록한다.
 * date를 생략하면 Asia/Seoul 기준 오늘이다. 같은 날짜로 여러 번 호출해도 결과 행은 날짜별 1건이다.
 */
@RestController
@Profile({ "local", "test" })
class SettlementAdminController {

	private final SettlementService settlements;
	private final ReconciliationService reconciliations;

	SettlementAdminController(SettlementService settlements, ReconciliationService reconciliations) {
		this.settlements = settlements;
		this.reconciliations = reconciliations;
	}

	record SettlementResponse(LocalDate settlementDate, long totalCount, long totalAmount, String status) {
	}

	record MismatchResponse(ReconciliationMismatch.Type type, Long transactionId, Long accountId,
			String externalReferenceId, String expected, String actual) {
	}

	record ReconciliationResponse(LocalDate reportDate, String status, long mismatchCount,
			List<MismatchResponse> mismatches) {
	}

	@PostMapping("/api/admin/settlements/run")
	SettlementResponse runSettlement(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
		Settlement s = settlements.run(date == null ? BusinessDay.today() : date);
		return new SettlementResponse(s.getSettlementDate(), s.getTotalCount(), s.getTotalAmount(), s.getStatus());
	}

	@PostMapping("/api/admin/reconciliations/run")
	ReconciliationResponse runReconciliation(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
		ReconciliationService.Result r = reconciliations.run(date == null ? BusinessDay.today() : date);
		return new ReconciliationResponse(r.report().getReportDate(), r.report().getStatus(),
				r.report().getMismatchCount(),
				r.mismatches().stream().map(m -> new MismatchResponse(m.getType(), m.getTransactionId(),
						m.getAccountId(), m.getExternalReferenceId(), m.getExpectedValue(), m.getActualValue()))
						.toList());
	}
}
