package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.payguard.bank.MockBankClient;
import com.payguard.bank.MockBankClient.SendScenario;
import com.payguard.bank.MockBankClient.StatusScenario;
import com.payguard.external.OutboxWorker;

/** 스케줄러는 build.gradle에서 꺼 두고 작업자를 직접 호출한다. 기본 최대 시도 횟수는 5회다. */
@SpringBootTest
@AutoConfigureMockMvc
class ExternalTransferRecoveryTests {

	private static final int MAX_ATTEMPTS = 5;

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired MockBankClient bank;
	@Autowired OutboxWorker worker;

	@Test
	void successfulExternalTransferReservesThenConfirms() throws Exception {
		Funded f = funded(10_000);
		String key = key();

		MockHttpServletResponse first = external(f.owner, f.account, 3_000, key);
		Req r = req(first);

		assertThat(first.getStatus()).isEqualTo(202);
		assertThat(txStatus(r.tx)).isEqualTo("PENDING_EXTERNAL");
		assertThat(outboxStatus(r.tx)).isEqualTo("PENDING");
		assertThat(balance(f.account)).isEqualTo(10_000);
		assertThat(reserved(f.account)).isEqualTo(3_000);

		MockHttpServletResponse replay = external(f.owner, f.account, 3_000, key);
		assertThat(replay.getStatus()).isEqualTo(202);
		assertThat(replay.getContentAsString()).isEqualTo(first.getContentAsString());
		assertThat(reserved(f.account)).isEqualTo(3_000);

		worker.processDue();

		assertThat(txStatus(r.tx)).isEqualTo("COMPLETED");
		assertThat(outboxStatus(r.tx)).isEqualTo("COMPLETED");
		assertThat(balance(f.account)).isEqualTo(7_000).isEqualTo(ledgerBalance(f.account));
		assertThat(reserved(f.account)).isZero();
		assertThat(ledgerRows(r.tx)).containsExactlyInAnyOrder("USER_ACCOUNT:DEBIT:3000",
				"EXTERNAL_CLEARING:CREDIT:3000");
		assertThat(bank.executionCount(r.ref)).isEqualTo(1);
	}

	@Test
	void responseLostAfterBankSuccessIsRecoveredByStatusQuery() throws Exception {
		Funded f = funded(10_000);
		Req r = req(external(f.owner, f.account, 3_000, key()));
		bank.onSend(r.ref, SendScenario.SUCCESS_RESPONSE_LOST);

		worker.processDue();

		assertThat(txStatus(r.tx)).isEqualTo("PENDING_EXTERNAL");
		assertThat(outboxStatus(r.tx)).isEqualTo("PENDING");
		assertThat(retryCount(r.tx)).isEqualTo(1);
		assertThat(balance(f.account)).isEqualTo(10_000);
		assertThat(reserved(f.account)).isEqualTo(3_000);
		assertThat(bank.executionCount(r.ref)).isEqualTo(1);

		worker.processDue();
		assertThat(txStatus(r.tx)).as("재시도 시각 전에는 처리하지 않는다").isEqualTo("PENDING_EXTERNAL");

		makeDue(r.tx);
		worker.processDue();

		assertThat(txStatus(r.tx)).isEqualTo("COMPLETED");
		assertThat(outboxStatus(r.tx)).isEqualTo("COMPLETED");
		assertThat(balance(f.account)).isEqualTo(7_000).isEqualTo(ledgerBalance(f.account));
		assertThat(reserved(f.account)).isZero();
		assertThat(bank.executionCount(r.ref)).isEqualTo(1);
	}

	@Test
	void confirmedBankFailureReleasesReservation() throws Exception {
		Funded f = funded(10_000);
		Req r = req(external(f.owner, f.account, 3_000, key()));
		bank.onSend(r.ref, SendScenario.FAILED);

		worker.processDue();

		assertThat(txStatus(r.tx)).isEqualTo("FAILED");
		assertThat(outboxStatus(r.tx)).isEqualTo("COMPLETED");
		assertThat(balance(f.account)).isEqualTo(10_000).isEqualTo(ledgerBalance(f.account));
		assertThat(reserved(f.account)).isZero();
		assertThat(ledgerRows(r.tx)).isEmpty();
		assertThat(bank.executionCount(r.ref)).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "NOT_FOUND", "PENDING", "STATUS_TIMEOUT" })
	void unconfirmedResultBeyondRetryLimitGoesToManualReviewWithoutRefund(String scenario) throws Exception {
		Funded f = funded(10_000);
		Req r = req(external(f.owner, f.account, 3_000, key()));
		switch (scenario) {
			case "NOT_FOUND" -> bank.onSend(r.ref, SendScenario.TIMEOUT_NOT_RECEIVED);
			case "PENDING" -> bank.onSend(r.ref, SendScenario.ACCEPTED_PENDING);
			default -> {
				bank.onSend(r.ref, SendScenario.TIMEOUT_NOT_RECEIVED);
				bank.onStatus(r.ref, StatusScenario.TIMEOUT);
			}
		}

		for (int attempt = 1; attempt < MAX_ATTEMPTS; attempt++) {
			worker.processDue();
			assertThat(txStatus(r.tx)).isEqualTo("PENDING_EXTERNAL");
			assertThat(outboxStatus(r.tx)).isEqualTo("PENDING");
			assertThat(retryCount(r.tx)).isEqualTo(attempt);
			assertThat(reserved(f.account)).isEqualTo(3_000);
			makeDue(r.tx);
		}
		worker.processDue();

		assertThat(txStatus(r.tx)).isEqualTo("MANUAL_REVIEW");
		assertThat(outboxStatus(r.tx)).isEqualTo("MANUAL_REVIEW");
		assertThat(balance(f.account)).isEqualTo(10_000).isEqualTo(ledgerBalance(f.account));
		assertThat(reserved(f.account)).isEqualTo(3_000);
		assertThat(ledgerRows(r.tx)).isEmpty();

		makeDue(r.tx);
		worker.processDue();
		assertThat(txStatus(r.tx)).as("MANUAL_REVIEW는 작업자가 다시 가져가지 않는다").isEqualTo("MANUAL_REVIEW");
	}

	@Test
	void restartRecoversTransfersLeftUnsettledAfterBankSuccess() throws Exception {
		Funded f = funded(10_000);
		// 은행 송금은 성공했지만 내부 반영 전에 앱이 중단된 상태: 거래 PENDING_EXTERNAL, Outbox PENDING.
		Req pending = req(external(f.owner, f.account, 2_000, key()));
		bank.recordSuccess(pending.ref);
		// 은행 호출 중 중단되어 PROCESSING으로 남고 lease가 지난 이벤트.
		Req stuck = req(external(f.owner, f.account, 3_000, key()));
		bank.recordSuccess(stuck.ref);
		jdbc.update("UPDATE outbox_events SET status = 'PROCESSING', retry_count = 1,"
				+ " next_retry_at = '2000-01-01 00:00:00' WHERE transaction_id = ?", stuck.tx);
		assertThat(reserved(f.account)).isEqualTo(5_000);

		worker.processDue();

		for (Req r : List.of(pending, stuck)) {
			assertThat(txStatus(r.tx)).isEqualTo("COMPLETED");
			assertThat(outboxStatus(r.tx)).isEqualTo("COMPLETED");
			assertThat(bank.executionCount(r.ref)).isEqualTo(1);
			assertThat(ledgerRows(r.tx)).hasSize(2);
		}
		assertThat(balance(f.account)).isEqualTo(5_000).isEqualTo(ledgerBalance(f.account));
		assertThat(reserved(f.account)).isZero();
	}

	@Test
	void concurrentWorkersSettleEachEventOnce() throws Exception {
		Funded f = funded(10_000);
		Req r = req(external(f.owner, f.account, 3_000, key()));

		ExecutorService pool = Executors.newFixedThreadPool(4);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<CompletableFuture<Integer>> runs = java.util.stream.IntStream.range(0, 4)
					.mapToObj(i -> CompletableFuture.supplyAsync(() -> {
						try {
							start.await();
						}
						catch (InterruptedException e) {
							throw new IllegalStateException(e);
						}
						return worker.processDue();
					}, pool)).toList();
			start.countDown();
			runs.forEach(CompletableFuture::join);
		}
		finally {
			pool.shutdown();
		}

		assertThat(txStatus(r.tx)).isEqualTo("COMPLETED");
		assertThat(bank.executionCount(r.ref)).isEqualTo(1);
		assertThat(ledgerRows(r.tx)).hasSize(2);
		assertThat(balance(f.account)).isEqualTo(7_000).isEqualTo(ledgerBalance(f.account));
		assertThat(reserved(f.account)).isZero();
	}

	@Test
	void reservationCountsAgainstAvailableBalanceAndInputIsValidated() throws Exception {
		Funded f = funded(10_000);
		long stranger = createUser();

		assertThat(external(f.owner, f.account, 6_000, key()).getStatus()).isEqualTo(202);
		assertThat(external(f.owner, f.account, 6_000, key()).getStatus()).as("가용 잔액 4,000원").isEqualTo(409);
		assertThat(external(f.owner, f.account, 0, key()).getStatus()).isEqualTo(400);
		assertThat(external(f.owner, f.account, -1, key()).getStatus()).isEqualTo(400);
		assertThat(send(f.owner, key(), "{\"fromAccountId\":" + f.account
				+ ",\"toBankCode\":\"088\",\"toAccountNumber\":\"12345678\",\"amount\":1.5}").getStatus()).isEqualTo(400);
		assertThat(send(f.owner, key(), "{\"fromAccountId\":" + f.account
				+ ",\"toBankCode\":\"X\",\"toAccountNumber\":\"12345678\",\"amount\":100}").getStatus()).isEqualTo(400);
		assertThat(external(f.owner, f.account, 1_000, null).getStatus()).isEqualTo(400);
		assertThat(external(stranger, f.account, 1_000, key()).getStatus()).isEqualTo(403);

		assertThat(balance(f.account)).isEqualTo(10_000);
		assertThat(reserved(f.account)).isEqualTo(6_000);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE from_account_id = ?", Long.class,
				f.account)).isEqualTo(1);
	}

	record Funded(long owner, long account) {
	}

	record Req(long tx, String ref) {
	}

	private Funded funded(long amount) throws Exception {
		long owner = createUser();
		long account = id(mvc.perform(post("/api/accounts").header("X-User-Id", owner)).andReturn().getResponse());
		MockHttpServletResponse deposit = mvc.perform(post("/api/accounts/" + account + "/deposits")
				.contentType(MediaType.APPLICATION_JSON).header("X-User-Id", owner).header("Idempotency-Key", key())
				.content("{\"amount\":" + amount + "}")).andReturn().getResponse();
		assertThat(deposit.getStatus()).isEqualTo(201);
		return new Funded(owner, account);
	}

	private MockHttpServletResponse external(long user, long account, long amount, String key) throws Exception {
		return send(user, key, "{\"fromAccountId\":" + account
				+ ",\"toBankCode\":\"088\",\"toAccountNumber\":\"12345678901\",\"amount\":" + amount + "}");
	}

	private MockHttpServletResponse send(long user, String key, String body) throws Exception {
		var request = post("/api/transfers/external").contentType(MediaType.APPLICATION_JSON)
				.header("X-User-Id", user).content(body);
		if (key != null) {
			request.header("Idempotency-Key", key);
		}
		return mvc.perform(request).andReturn().getResponse();
	}

	private static Req req(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).isEqualTo(202);
		String body = response.getContentAsString();
		assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("PENDING_EXTERNAL");
		return new Req(((Number) JsonPath.read(body, "$.id")).longValue(), JsonPath.read(body, "$.externalReferenceId"));
	}

	private void makeDue(long tx) {
		jdbc.update("UPDATE outbox_events SET next_retry_at = '2000-01-01 00:00:00' WHERE transaction_id = ?", tx);
	}

	private String txStatus(long tx) {
		return jdbc.queryForObject("SELECT status FROM transactions WHERE id = ?", String.class, tx);
	}

	private String outboxStatus(long tx) {
		return jdbc.queryForObject("SELECT status FROM outbox_events WHERE transaction_id = ?", String.class, tx);
	}

	private int retryCount(long tx) {
		return jdbc.queryForObject("SELECT retry_count FROM outbox_events WHERE transaction_id = ?", Integer.class, tx);
	}

	private long balance(long account) {
		return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, account);
	}

	private long reserved(long account) {
		return jdbc.queryForObject("SELECT reserved_amount FROM accounts WHERE id = ?", Long.class, account);
	}

	private long ledgerBalance(long account) {
		return jdbc.queryForObject("""
				SELECT COALESCE(SUM(CASE entry_type WHEN 'CREDIT' THEN amount ELSE -amount END), 0)
				FROM ledger_entries WHERE account_id = ?""", Long.class, account);
	}

	private List<String> ledgerRows(long tx) {
		return jdbc.queryForList("SELECT CONCAT(account_code, ':', entry_type, ':', amount) FROM ledger_entries"
				+ " WHERE transaction_id = ?", String.class, tx);
	}

	private long createUser() throws Exception {
		return id(mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + UUID.randomUUID() + "@test.local\",\"name\":\"t\"}")).andReturn().getResponse());
	}

	private static long id(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).isEqualTo(201);
		return ((Number) JsonPath.read(response.getContentAsString(), "$.id")).longValue();
	}

	private static String key() {
		return UUID.randomUUID().toString();
	}
}
