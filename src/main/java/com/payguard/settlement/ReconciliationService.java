package com.payguard.settlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.EntityManager;

import com.payguard.bank.BankClient;
import com.payguard.bank.BankCommunicationException;
import com.payguard.bank.BankTransferStatus;
import com.payguard.settlement.ReconciliationMismatch.Type;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 대사. 불일치를 찾아 리포트로 남기기만 하고 잔액·원장·거래 상태는 바꾸지 않는다.
 * <ul>
 * <li>LEDGER_IMBALANCE: 기준일 COMPLETED 거래의 원장 DEBIT 합 ≠ CREDIT 합(원장이 없는 경우 포함).</li>
 * <li>BALANCE_MISMATCH: 실행 시점 모든 계좌의 balance ≠ 원장(CREDIT − DEBIT). expected=원장, actual=잔액.</li>
 * <li>EXTERNAL_MISMATCH: 기준일 외부 송금 중 내부 COMPLETED인데 은행이 SUCCESS가 아니거나, 내부 FAILED인데 은행이
 * SUCCESS인 경우. 은행 조회 실패도 확인 불가로 기록한다. expected=은행 결과, actual=내부 상태.</li>
 * </ul>
 * 조회는 읽기 전용 트랜잭션 하나(같은 스냅샷)에서, 은행 조회는 트랜잭션 밖에서 하고, 저장은 별도 트랜잭션에서 한다.
 * 같은 날짜 리포트는 1건이며 재실행하면 행을 잠그고 이전 불일치를 새 결과로 교체한다.
 */
@Service
public class ReconciliationService {

	private final EntityManager em;
	private final BankClient bank;
	private final ReconciliationReportRepository reports;
	private final ReconciliationMismatchRepository mismatches;
	private final TransactionTemplate readTx;
	private final TransactionTemplate writeTx;

	ReconciliationService(EntityManager em, BankClient bank, ReconciliationReportRepository reports,
			ReconciliationMismatchRepository mismatches, PlatformTransactionManager txManager) {
		this.em = em;
		this.bank = bank;
		this.reports = reports;
		this.mismatches = mismatches;
		this.readTx = new TransactionTemplate(txManager);
		this.readTx.setReadOnly(true);
		this.writeTx = new TransactionTemplate(txManager);
	}

	public record Result(ReconciliationReport report, List<ReconciliationMismatch> mismatches) {
	}

	private record ExternalRow(long transactionId, String status, String referenceId) {
	}

	private record Snapshot(List<ReconciliationMismatch> found, List<ExternalRow> externals) {
	}

	public Result run(LocalDate date) {
		BusinessDay day = BusinessDay.of(date);
		Snapshot snapshot = readTx.execute(s -> new Snapshot(
				concat(ledgerImbalances(day), balanceMismatches()), externalTransfers(day)));
		List<ReconciliationMismatch> found = new ArrayList<>(snapshot.found());
		for (ExternalRow row : snapshot.externals()) {
			compareWithBank(row, found);
		}
		return writeTx.execute(s -> save(date, found));
	}

	private List<ReconciliationMismatch> ledgerImbalances(BusinessDay day) {
		List<?> rows = em.createNativeQuery("""
				SELECT t.id,
					COALESCE(SUM(CASE l.entry_type WHEN 'DEBIT' THEN l.amount END), 0) AS debit,
					COALESCE(SUM(CASE l.entry_type WHEN 'CREDIT' THEN l.amount END), 0) AS credit
				FROM transactions t LEFT JOIN ledger_entries l ON l.transaction_id = t.id
				WHERE t.status = 'COMPLETED' AND t.created_at >= :from AND t.created_at < :to
				GROUP BY t.id
				HAVING debit <> credit OR debit = 0
				ORDER BY t.id""").setParameter("from", day.from()).setParameter("to", day.to()).getResultList();
		return rows.stream().map(r -> (Object[]) r)
				.map(r -> new ReconciliationMismatch(Type.LEDGER_IMBALANCE, num(r[0]), null, null,
						"DEBIT=" + r[1], "CREDIT=" + r[2]))
				.toList();
	}

	private List<ReconciliationMismatch> balanceMismatches() {
		List<?> rows = em.createNativeQuery("""
				SELECT a.id, a.balance,
					COALESCE(SUM(CASE l.entry_type WHEN 'CREDIT' THEN l.amount ELSE -l.amount END), 0) AS ledger
				FROM accounts a LEFT JOIN ledger_entries l ON l.account_id = a.id
				GROUP BY a.id, a.balance
				HAVING a.balance <> ledger
				ORDER BY a.id""").getResultList();
		return rows.stream().map(r -> (Object[]) r)
				.map(r -> new ReconciliationMismatch(Type.BALANCE_MISMATCH, null, num(r[0]), null,
						r[2].toString(), r[1].toString()))
				.toList();
	}

	private List<ExternalRow> externalTransfers(BusinessDay day) {
		List<?> rows = em.createNativeQuery("""
				SELECT t.id, t.status, e.external_reference_id
				FROM transactions t JOIN external_transfers e ON e.transaction_id = t.id
				WHERE t.type = 'EXTERNAL_TRANSFER' AND t.status IN ('COMPLETED', 'FAILED')
					AND t.created_at >= :from AND t.created_at < :to
				ORDER BY t.id""").setParameter("from", day.from()).setParameter("to", day.to()).getResultList();
		return rows.stream().map(r -> (Object[]) r)
				.map(r -> new ExternalRow(num(r[0]), (String) r[1], (String) r[2])).toList();
	}

	private void compareWithBank(ExternalRow row, List<ReconciliationMismatch> found) {
		String bankResult;
		try {
			BankTransferStatus status = bank.getTransferStatus(row.referenceId());
			boolean bankSucceeded = status == BankTransferStatus.SUCCESS;
			if (bankSucceeded == "COMPLETED".equals(row.status())) {
				return;
			}
			bankResult = status.name();
		}
		catch (BankCommunicationException e) {
			bankResult = "UNCONFIRMED";
		}
		found.add(new ReconciliationMismatch(Type.EXTERNAL_MISMATCH, row.transactionId(), null, row.referenceId(),
				bankResult, row.status()));
	}

	private Result save(LocalDate date, List<ReconciliationMismatch> found) {
		em.createNativeQuery("""
				INSERT IGNORE INTO reconciliation_reports (report_date, mismatch_count, status)
				VALUES (:date, 0, 'RUNNING')""").setParameter("date", date).executeUpdate();
		ReconciliationReport report = reports.findForUpdateByReportDate(date).orElseThrow();
		mismatches.deleteByReportId(report.getId());
		for (ReconciliationMismatch m : found) {
			m.attachTo(report.getId());
			mismatches.save(m);
		}
		report.complete(found.size());
		return new Result(report, List.copyOf(found));
	}

	private static long num(Object value) {
		return new BigDecimal(value.toString()).longValueExact();
	}

	private static <T> List<T> concat(List<T> a, List<T> b) {
		List<T> all = new ArrayList<>(a);
		all.addAll(b);
		return all;
	}
}
