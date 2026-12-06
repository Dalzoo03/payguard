package com.payguard.external;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 회귀: 여러 작업자가 서로 다른 이벤트를 동시에 claim하면 REPEATABLE READ에서 idx_outbox_due 끝(supremum)에
 * 서로 갭 락을 잡은 채, claim UPDATE가 옮겨 가는 인덱스 끝 위치에 insert intention 락을 기다려 데드락이 났다.
 */
@SpringBootTest
class OutboxClaimConcurrencyTests {

	@Autowired ExternalTransferService service;
	@Autowired JdbcTemplate jdbc;

	@Test
	void concurrentSingleEventClaimsDoNotDeadlock() throws Exception {
		int n = 8;
		for (int round = 0; round < 20; round++) {
			List<Long> txs = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				txs.add(service.request(fundedUser(), lastAccount, "088", "12345678901", 1_000).transaction().getId());
			}
			List<Long> roundEvents = jdbc.queryForList("SELECT id FROM outbox_events WHERE transaction_id IN ("
					+ String.join(",", txs.stream().map(String::valueOf).toList()) + ")", Long.class);
			assertThat(roundEvents).hasSize(n);
			// claim은 next_retry_at, id 순이라 다른 테스트가 남긴 처리 대상 이벤트(예: 2000-01-01로 당겨 둔 이벤트)가 먼저 잡힐 수 있다.
			// 이번 라운드 이벤트를 그보다 앞선 과거 시각으로 당겨, 순차 drain까지 이 n건이 먼저 claim되게 한다.
			jdbc.update("UPDATE outbox_events SET next_retry_at = '1999-01-01 00:00:00' WHERE id IN ("
					+ String.join(",", roundEvents.stream().map(String::valueOf).toList()) + ")");
			ExecutorService pool = Executors.newFixedThreadPool(n);
			CountDownLatch start = new CountDownLatch(1);
			try {
				List<CompletableFuture<List<ExternalTransferService.Attempt>>> claims = IntStream.range(0, n)
						.mapToObj(i -> CompletableFuture.supplyAsync(() -> {
							try {
								start.await();
							}
							catch (InterruptedException e) {
								throw new IllegalStateException(e);
							}
							return service.claimDue(1);
						}, pool)).toList();
				start.countDown();
				List<Long> claimed = new ArrayList<>();
				claims.forEach(c -> c.join().forEach(a -> claimed.add(a.eventId())));
				// SKIP LOCKED는 다른 작업자가 잠깐 잠근 행을 건너뛰므로 일부 작업자는 빈 결과를 받을 수 있다(다음 주기에 처리).
				// 빈 결과로 중복 검증이 통과하지 않도록, 동시 단계에서 최소 한 건은 잡혔는지 확인하고
				// 남은 이벤트를 순차로 마저 가져와 이번 라운드 이벤트 n건이 모두 정확히 한 번씩 claim됐는지 확인한다.
				assertThat(claimed).isNotEmpty().doesNotHaveDuplicates();
				for (int i = 0; i < 100 && !claimed.containsAll(roundEvents); i++) {
					service.claimDue(1).forEach(a -> claimed.add(a.eventId()));
				}
				assertThat(claimed).doesNotHaveDuplicates().containsAll(roundEvents);
				assertThat(claimed.stream().filter(roundEvents::contains)).hasSize(n);
			}
			finally {
				pool.shutdown();
			}
			// 이번 라운드 이벤트가 다른 테스트의 작업자에게 잡히지 않도록 수동 검토로 빼 둔다(예약 자금만 남고 잔액·원장은 그대로다).
			for (long tx : txs) {
				jdbc.update("UPDATE outbox_events SET status = 'MANUAL_REVIEW' WHERE transaction_id = ?", tx);
			}
		}
	}

	private long lastAccount;

	/** 잔액과 원장이 맞도록 충전 거래·원장까지 넣은 계좌를 만들고 소유자 ID를 돌려준다. */
	private long fundedUser() {
		jdbc.update("INSERT INTO users (email, password_hash, name) VALUES (CONCAT(UUID(), '@test.local'), '-', 't')");
		long user = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		jdbc.update("INSERT INTO accounts (user_id, account_number, balance)"
				+ " VALUES (?, LEFT(REPLACE(UUID(), '-', ''), 30), 10000)", user);
		lastAccount = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		jdbc.update("INSERT INTO transactions (to_account_id, amount, type, status) VALUES (?, 10000, 'DEPOSIT', 'COMPLETED')",
				lastAccount);
		long tx = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
		jdbc.update("INSERT INTO ledger_entries (transaction_id, account_code, entry_type, amount)"
				+ " VALUES (?, 'SYSTEM_FUNDING', 'DEBIT', 10000)", tx);
		jdbc.update("INSERT INTO ledger_entries (transaction_id, account_id, account_code, entry_type, amount)"
				+ " VALUES (?, ?, 'USER_ACCOUNT', 'CREDIT', 10000)", tx, lastAccount);
		return user;
	}
}
