package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.payguard.bank.MockBankClient;
import com.payguard.bank.MockBankClient.SendScenario;
import com.payguard.external.OutboxWorker;

/**
 * 정산·대사 통합 테스트. DB는 다른 테스트와 공유하므로, 이 테스트가 만든 거래의 created_at을 무작위 과거 날짜로 옮겨
 * 그 날짜만 집계·대사한다. 잔액 대사는 전체 계좌 대상이고 공유 DB에는 다른 테스트가 일부러 조작한 계좌(예: 잔액 오버플로
 * 테스트)가 남으므로, 불일치 검증은 이 테스트가 만든 계좌·거래로 한정한다. 잔액을 조작한 테스트는 끝에 원래 값으로 되돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettlementReconciliationTests {

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired MockBankClient bank;
	@Autowired OutboxWorker worker;

	@Test
	void healthyDaySettlesExactlyAndReconcilesWithoutMismatchEvenWhenRerun() throws Exception {
		LocalDate date = uniqueDate();
		long a = user(), b = user();
		long accA = account(a), accB = account(b);
		long dep = txId(deposit(a, accA, 10_000));
		long tr = txId(call("/api/transfers/internal", a,
				"{\"fromAccountId\":" + accA + ",\"toAccountId\":" + accB + ",\"amount\":2500}"));
		long ext = txId(external(a, accA, 3_000));
		worker.processDue();
		assertThat(jdbc.queryForObject("SELECT status FROM transactions WHERE id = ?", String.class, ext))
				.isEqualTo("COMPLETED");
		moveTo(date, dep, tr, ext);

		String settlement1 = run("/api/admin/settlements/run", date);
		String recon1 = run("/api/admin/reconciliations/run", date);

		assertThat((Integer) JsonPath.read(settlement1, "$.totalCount")).isEqualTo(3);
		assertThat(((Number) JsonPath.read(settlement1, "$.totalAmount")).longValue()).isEqualTo(15_500);
		assertThat((String) JsonPath.read(settlement1, "$.status")).isEqualTo("COMPLETED");
		assertThat(mine(recon1, List.of(accA, accB), List.of(dep, tr, ext))).isEmpty();

		// 재실행: 같은 결과, 날짜별 1행.
		assertThat(run("/api/admin/settlements/run", date)).isEqualTo(settlement1);
		assertThat(run("/api/admin/reconciliations/run", date)).isEqualTo(recon1);
		assertThat(count("SELECT COUNT(*) FROM settlements WHERE settlement_date = ?", date)).isEqualTo(1);
		assertThat(count("SELECT COUNT(*) FROM reconciliation_reports WHERE report_date = ?", date)).isEqualTo(1);
		assertThat(mismatchRows(date)).isEqualTo(((Number) JsonPath.read(recon1, "$.mismatchCount")).longValue());
	}

	@Test
	void corruptedBalanceIsReportedButNotOverwrittenAndRerunDoesNotDuplicate() throws Exception {
		LocalDate date = uniqueDate();
		long u = user();
		long acc = account(u);
		moveTo(date, txId(deposit(u, acc, 10_000)));
		jdbc.update("UPDATE accounts SET balance = 9999 WHERE id = ?", acc);
		try {
			String first = run("/api/admin/reconciliations/run", date);
			String second = run("/api/admin/reconciliations/run", date);

			assertThat(second).isEqualTo(first);
			List<Map<String, Object>> found = JsonPath.read(first,
					"$.mismatches[?(@.type == 'BALANCE_MISMATCH' && @.accountId == " + acc + ")]");
			assertThat(found).singleElement().satisfies(m -> {
				assertThat(m.get("expected")).isEqualTo("10000");
				assertThat(m.get("actual")).isEqualTo("9999");
			});
			assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, acc))
					.as("대사는 잔액을 보정하지 않는다").isEqualTo(9_999);
			assertThat(mismatchRows(date)).isEqualTo(((Number) JsonPath.read(first, "$.mismatchCount")).longValue());
		}
		finally {
			jdbc.update("UPDATE accounts SET balance = 10000 WHERE id = ?", acc);
		}
	}

	@Test
	void bankSuccessForInternallyFailedTransferIsExternalMismatch() throws Exception {
		LocalDate date = uniqueDate();
		long u = user();
		long acc = account(u);
		long dep = txId(deposit(u, acc, 10_000));
		MockHttpServletResponse res = external(u, acc, 3_000);
		long ext = txId(res);
		String ref = JsonPath.read(res.getContentAsString(), "$.externalReferenceId");
		bank.onSend(ref, SendScenario.FAILED);
		worker.processDue();
		assertThat(jdbc.queryForObject("SELECT status FROM transactions WHERE id = ?", String.class, ext))
				.isEqualTo("FAILED");
		moveTo(date, dep, ext);
		// 은행 쪽에는 송금 성공 기록이 있는 불일치를 주입한다.
		bank.recordSuccess(ref);

		String recon = run("/api/admin/reconciliations/run", date);

		assertThat(mine(recon, List.of(acc), List.of(dep, ext))).singleElement().satisfies(m -> {
			assertThat(m.get("type")).isEqualTo("EXTERNAL_MISMATCH");
			assertThat(((Number) m.get("transactionId")).longValue()).isEqualTo(ext);
			assertThat(m.get("expected")).isEqualTo("SUCCESS");
			assertThat(m.get("actual")).isEqualTo("FAILED");
		});
		assertThat(jdbc.queryForObject("SELECT status FROM transactions WHERE id = ?", String.class, ext))
				.as("대사는 거래 상태를 바꾸지 않는다").isEqualTo("FAILED");
		assertThat(run("/api/admin/reconciliations/run", date)).isEqualTo(recon);
		assertThat(mismatchRows(date)).isEqualTo(((Number) JsonPath.read(recon, "$.mismatchCount")).longValue());
	}

	@Test
	void completedTransferWithoutBankRecordIsExternalMismatch() throws Exception {
		LocalDate date = uniqueDate();
		long u = user();
		long acc = account(u);
		long dep = txId(deposit(u, acc, 10_000));
		MockHttpServletResponse res = external(u, acc, 3_000);
		long ext = txId(res);
		String ref = JsonPath.read(res.getContentAsString(), "$.externalReferenceId");
		worker.processDue();
		moveTo(date, dep, ext);
		// 내부 완료 건을 은행 내역으로 확인할 수 없는 상황: 은행 조회가 응답하지 않는다.
		bank.onStatus(ref, MockBankClient.StatusScenario.TIMEOUT);

		String recon = run("/api/admin/reconciliations/run", date);

		assertThat(mine(recon, List.of(acc), List.of(dep, ext))).singleElement().satisfies(m -> {
			assertThat(m.get("type")).isEqualTo("EXTERNAL_MISMATCH");
			assertThat(m.get("externalReferenceId")).isEqualTo(ref);
			assertThat(m.get("expected")).isEqualTo("UNCONFIRMED");
			assertThat(m.get("actual")).isEqualTo("COMPLETED");
		});
	}

	@Test
	void completedTransactionWithUnbalancedLedgerIsLedgerImbalance() throws Exception {
		LocalDate date = uniqueDate();
		long u = user();
		long acc = account(u);
		long dep = txId(deposit(u, acc, 10_000));
		moveTo(date, dep);
		// DEBIT만 있고 CREDIT이 빠진 COMPLETED 거래를 직접 주입한다(계좌 잔액·원장 합계는 영향 없음).
		jdbc.update("INSERT INTO transactions (to_account_id, amount, type, status, created_at)"
				+ " VALUES (?, 500, 'DEPOSIT', 'COMPLETED', ?)", acc, date + " 12:00:00");
		long orphan = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		jdbc.update("INSERT INTO ledger_entries (transaction_id, account_code, entry_type, amount)"
				+ " VALUES (?, 'SYSTEM_FUNDING', 'DEBIT', 500)", orphan);

		String recon = run("/api/admin/reconciliations/run", date);

		assertThat(mine(recon, List.of(acc), List.of(dep, orphan))).singleElement().satisfies(m -> {
			assertThat(m.get("type")).isEqualTo("LEDGER_IMBALANCE");
			assertThat(((Number) m.get("transactionId")).longValue()).isEqualTo(orphan);
		});
	}

	private String run(String path, LocalDate date) throws Exception {
		MockHttpServletResponse res = mvc.perform(post(path).param("date", date.toString())).andReturn().getResponse();
		assertThat(res.getStatus()).isEqualTo(200);
		return res.getContentAsString();
	}

	/** 리포트 중 주어진 계좌·거래에 관한 불일치만. */
	private static List<Map<String, Object>> mine(String recon, List<Long> accounts, List<Long> txs) {
		List<Map<String, Object>> all = JsonPath.read(recon, "$.mismatches");
		return all.stream().filter(m -> in(m.get("accountId"), accounts) || in(m.get("transactionId"), txs)).toList();
	}

	private static boolean in(Object id, List<Long> ids) {
		return id != null && ids.contains(((Number) id).longValue());
	}

	private void moveTo(LocalDate date, long... txIds) {
		for (long id : txIds) {
			jdbc.update("UPDATE transactions SET created_at = ? WHERE id = ?", date + " 12:00:00", id);
		}
	}

	private long mismatchRows(LocalDate date) {
		return count("SELECT COUNT(*) FROM reconciliation_mismatches m JOIN reconciliation_reports r"
				+ " ON r.id = m.report_id WHERE r.report_date = ?", date);
	}

	private long count(String sql, LocalDate date) {
		return jdbc.queryForObject(sql, Long.class, date.toString());
	}

	/**
	 * 공유 DB에서 아직 쓰이지 않은 과거 날짜를 결정적으로 고른다. 1990~2000년 구간에서 정산·대사·거래가 쓴 가장 늦은 날짜
	 * 다음(시간대 차이 여유로 +2일)을 쓴다. 이전 실행이 무작위로 남긴 날짜와도 겹치지 않는다.
	 */
	private LocalDate uniqueDate() {
		String max = jdbc.queryForObject("""
				SELECT GREATEST(
				  COALESCE((SELECT MAX(settlement_date) FROM settlements WHERE settlement_date BETWEEN '1990-01-01' AND '2000-12-31'), '1990-01-01'),
				  COALESCE((SELECT MAX(report_date) FROM reconciliation_reports WHERE report_date BETWEEN '1990-01-01' AND '2000-12-31'), '1990-01-01'),
				  COALESCE((SELECT MAX(DATE(created_at)) FROM transactions WHERE created_at BETWEEN '1990-01-01' AND '2000-12-31'), '1990-01-01'))
				""", String.class);
		return LocalDate.parse(max.substring(0, 10)).plusDays(2);
	}

	private long user() throws Exception {
		return TestAuth.register(mvc);
	}

	private long account(long user) throws Exception {
		return id(mvc.perform(post("/api/accounts").header("Authorization", TestAuth.bearer(user))).andReturn().getResponse());
	}

	private MockHttpServletResponse deposit(long user, long account, long amount) throws Exception {
		return call("/api/accounts/" + account + "/deposits", user, "{\"amount\":" + amount + "}");
	}

	private MockHttpServletResponse external(long user, long account, long amount) throws Exception {
		return call("/api/transfers/external", user, "{\"fromAccountId\":" + account
				+ ",\"toBankCode\":\"088\",\"toAccountNumber\":\"12345678901\",\"amount\":" + amount + "}");
	}

	private MockHttpServletResponse call(String path, long user, String body) throws Exception {
		return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
				.contentType(MediaType.APPLICATION_JSON).header("Authorization", TestAuth.bearer(user))
				.header("Idempotency-Key", UUID.randomUUID().toString()).content(body)).andReturn().getResponse();
	}

	private static long txId(MockHttpServletResponse res) throws Exception {
		assertThat(res.getStatus()).isBetween(200, 299);
		return ((Number) JsonPath.read(res.getContentAsString(), "$.id")).longValue();
	}

	private static long id(MockHttpServletResponse res) throws Exception {
		assertThat(res.getStatus()).isEqualTo(201);
		return ((Number) JsonPath.read(res.getContentAsString(), "$.id")).longValue();
	}
}
