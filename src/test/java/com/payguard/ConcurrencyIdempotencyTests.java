package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest
@AutoConfigureMockMvc
class ConcurrencyIdempotencyTests {

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;

	@Test
	void concurrentWithdrawalsNeverOverdraw() throws Exception {
		long owner = createUser();
		long from = createAccount(owner);
		long to = createAccount(createUser());
		deposit(owner, from, 10_000, key());

		List<Integer> statuses = concurrently(20, i -> transfer(owner, from, to, 1_000, key()).getStatus());

		assertThat(statuses).filteredOn(s -> s == 201).hasSize(10);
		assertThat(statuses).filteredOn(s -> s == 409).hasSize(10);
		assertThat(balance(from)).isZero().isEqualTo(ledgerBalance(from));
		assertThat(balance(to)).isEqualTo(10_000).isEqualTo(ledgerBalance(to));
	}

	@Test
	void concurrentDepositsAreAllApplied() throws Exception {
		long owner = createUser();
		long account = createAccount(owner);

		List<Integer> statuses = concurrently(10, i -> deposit(owner, account, 1_000, key()).getStatus());

		assertThat(statuses).containsOnly(201);
		assertThat(balance(account)).isEqualTo(10_000).isEqualTo(ledgerBalance(account));
	}

	@Test
	void opposingTransfersDoNotDeadlock() throws Exception {
		long alice = createUser();
		long bob = createUser();
		long a = createAccount(alice);
		long b = createAccount(bob);
		deposit(alice, a, 100_000, key());
		deposit(bob, b, 100_000, key());

		List<Integer> statuses = concurrently(40,
				i -> (i % 2 == 0 ? transfer(alice, a, b, 100, key()) : transfer(bob, b, a, 100, key())).getStatus());

		assertThat(statuses).containsOnly(201);
		assertThat(balance(a)).isEqualTo(100_000).isEqualTo(ledgerBalance(a));
		assertThat(balance(b)).isEqualTo(100_000).isEqualTo(ledgerBalance(b));
	}

	@Test
	void sequentialRetryReplaysStoredResponse() throws Exception {
		Pair p = fundedPair(10_000);
		String key = key();

		MockHttpServletResponse first = transfer(p.owner, p.from, p.to, 1_000, key);
		MockHttpServletResponse second = transfer(p.owner, p.from, p.to, 1_000, key);

		assertThat(first.getStatus()).isEqualTo(201);
		assertThat(second.getStatus()).isEqualTo(201);
		assertThat(second.getContentAsString()).isEqualTo(first.getContentAsString());
		assertThat(balance(p.from)).isEqualTo(9_000).isEqualTo(ledgerBalance(p.from));
		assertThat(transferCount(p.from)).isEqualTo(1);
	}

	@Test
	void depositRetryReplaysStoredResponse() throws Exception {
		long owner = createUser();
		long account = createAccount(owner);
		String key = key();

		MockHttpServletResponse first = deposit(owner, account, 500, key);
		MockHttpServletResponse second = deposit(owner, account, 500, key);

		assertThat(second.getStatus()).isEqualTo(201);
		assertThat(second.getContentAsString()).isEqualTo(first.getContentAsString());
		assertThat(balance(account)).isEqualTo(500).isEqualTo(ledgerBalance(account));
	}

	@Test
	void concurrentRetriesWithSameKeyMoveMoneyOnce() throws Exception {
		Pair p = fundedPair(10_000);
		String key = key();

		List<MockHttpServletResponse> responses = concurrently(10, i -> transfer(p.owner, p.from, p.to, 1_000, key));

		assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsOnly(201);
		assertThat(responses).extracting(r -> (Number) JsonPath.read(r.getContentAsString(), "$.id"))
				.map(Number::longValue).containsOnly(((Number) JsonPath.read(responses.get(0).getContentAsString(), "$.id")).longValue());
		assertThat(balance(p.from)).isEqualTo(9_000).isEqualTo(ledgerBalance(p.from));
		assertThat(transferCount(p.from)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key = ?",
				Long.class, key)).isEqualTo(1);
	}

	@Test
	void sameKeyWithDifferentRequestOrUserIsConflict() throws Exception {
		Pair p = fundedPair(10_000);
		long other = createAccount(createUser());
		long stranger = createUser();
		long strangerAccount = createAccount(stranger);
		deposit(stranger, strangerAccount, 10_000, key());
		String key = key();
		transfer(p.owner, p.from, p.to, 1_000, key);

		assertThat(transfer(p.owner, p.from, p.to, 2_000, key).getStatus()).isEqualTo(409);
		assertThat(transfer(p.owner, p.from, other, 1_000, key).getStatus()).isEqualTo(409);
		assertThat(transfer(stranger, strangerAccount, p.to, 1_000, key).getStatus()).isEqualTo(409);
		assertThat(deposit(p.owner, p.from, 1_000, key).getStatus()).isEqualTo(409);

		assertThat(balance(p.from)).isEqualTo(9_000);
		assertThat(balance(strangerAccount)).isEqualTo(10_000);
		assertThat(balance(other)).isZero();
	}

	@Test
	void missingOrBlankKeyIsBadRequest() throws Exception {
		Pair p = fundedPair(10_000);

		assertThat(transfer(p.owner, p.from, p.to, 1_000, null).getStatus()).isEqualTo(400);
		assertThat(transfer(p.owner, p.from, p.to, 1_000, "  ").getStatus()).isEqualTo(400);
		assertThat(deposit(p.owner, p.from, 1_000, null).getStatus()).isEqualTo(400);
		assertThat(deposit(p.owner, p.from, 1_000, "").getStatus()).isEqualTo(400);
		assertThat(balance(p.from)).isEqualTo(10_000);
	}

	@Test
	void failedRequestDoesNotConsumeKey() throws Exception {
		Pair p = fundedPair(1_000);
		String key = key();

		assertThat(transfer(p.owner, p.from, p.to, 2_000, key).getStatus()).isEqualTo(409);
		deposit(p.owner, p.from, 1_000, key());
		assertThat(transfer(p.owner, p.from, p.to, 2_000, key).getStatus()).isEqualTo(201);
		assertThat(balance(p.from)).isZero().isEqualTo(ledgerBalance(p.from));
	}

	interface Task<T> {
		T run(int i) throws Exception;
	}

	private static <T> List<T> concurrently(int n, Task<T> task) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(n);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<T>> futures = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				int idx = i;
				futures.add(pool.submit((Callable<T>) () -> {
					start.await();
					return task.run(idx);
				}));
			}
			start.countDown();
			List<T> results = new ArrayList<>();
			for (Future<T> f : futures) {
				results.add(f.get(30, TimeUnit.SECONDS));
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

	record Pair(long owner, long from, long to) {
	}

	private Pair fundedPair(long amount) throws Exception {
		long owner = createUser();
		long from = createAccount(owner);
		long to = createAccount(createUser());
		assertThat(deposit(owner, from, amount, key()).getStatus()).isEqualTo(201);
		return new Pair(owner, from, to);
	}

	private static String key() {
		return UUID.randomUUID().toString();
	}

	private long balance(long account) {
		return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, account);
	}

	private long ledgerBalance(long account) {
		return jdbc.queryForObject("""
				SELECT COALESCE(SUM(CASE entry_type WHEN 'CREDIT' THEN amount ELSE -amount END), 0)
				FROM ledger_entries WHERE account_id = ?""", Long.class, account);
	}

	private long transferCount(long from) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE from_account_id = ?", Long.class, from);
	}

	private MockHttpServletResponse deposit(long user, long account, long amount, String key) throws Exception {
		return send("/api/accounts/" + account + "/deposits", user, key, "{\"amount\":" + amount + "}");
	}

	private MockHttpServletResponse transfer(long user, long from, long to, long amount, String key) throws Exception {
		return send("/api/transfers/internal", user, key,
				"{\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":" + amount + "}");
	}

	private MockHttpServletResponse send(String url, long user, String key, String body) throws Exception {
		var request = post(url).contentType(MediaType.APPLICATION_JSON).header("X-User-Id", user).content(body);
		if (key != null) {
			request.header("Idempotency-Key", key);
		}
		return mvc.perform(request).andReturn().getResponse();
	}

	private long createUser() throws Exception {
		return id(mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + UUID.randomUUID() + "@test.local\",\"name\":\"t\"}")).andReturn().getResponse());
	}

	private long createAccount(long user) throws Exception {
		return id(mvc.perform(post("/api/accounts").header("X-User-Id", user)).andReturn().getResponse());
	}

	private static long id(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).isEqualTo(201);
		return ((Number) JsonPath.read(response.getContentAsString(), "$.id")).longValue();
	}
}
