package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.payguard.auth.JwtTokenProvider;
import com.payguard.ledger.LedgerEntryRepository;

@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest
@AutoConfigureMockMvc
class AccountLedgerTests {

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired JwtTokenProvider tokens;
	@MockitoSpyBean LedgerEntryRepository ledgerEntries;

	@Test
	void newAccountStartsEmpty() throws Exception {
		long user = createUser();
		long account = createAccount(user);

		getAccount(user, account).andExpect(status().isOk())
				.andExpect(jsonPath("$.balance").value(0))
				.andExpect(jsonPath("$.reservedAmount").value(0))
				.andExpect(jsonPath("$.availableBalance").value(0));
	}

	@Test
	void depositAndTransferKeepBalanceEqualToLedger() throws Exception {
		long alice = createUser();
		long bob = createUser();
		long from = createAccount(alice);
		long to = createAccount(bob);

		deposit(alice, from, "10000").andExpect(status().isCreated())
				.andExpect(jsonPath("$.type").value("DEPOSIT"))
				.andExpect(jsonPath("$.status").value("COMPLETED"));
		transfer(alice, from, to, "3000").andExpect(status().isCreated())
				.andExpect(jsonPath("$.type").value("TRANSFER"))
				.andExpect(jsonPath("$.status").value("COMPLETED"));

		assertThat(balance(from)).isEqualTo(7000).isEqualTo(ledgerBalance(from));
		assertThat(balance(to)).isEqualTo(3000).isEqualTo(ledgerBalance(to));
		assertThat(entries(from)).containsExactly(
				"DEPOSIT:SYSTEM_FUNDING:null:DEBIT:10000",
				"DEPOSIT:USER_ACCOUNT:" + from + ":CREDIT:10000",
				"TRANSFER:USER_ACCOUNT:" + from + ":DEBIT:3000",
				"TRANSFER:USER_ACCOUNT:" + to + ":CREDIT:3000");
	}

	@Test
	void historyIsNewestFirst() throws Exception {
		long alice = createUser();
		long from = createAccount(alice);
		long to = createAccount(createUser());
		deposit(alice, from, "500").andExpect(status().isCreated());
		transfer(alice, from, to, "200").andExpect(status().isCreated());

		mvc.perform(get("/api/accounts/{id}/transactions", from).header("Authorization", TestAuth.bearer(alice)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].type").value("TRANSFER"))
				.andExpect(jsonPath("$[0].fromAccountId").value(from))
				.andExpect(jsonPath("$[0].toAccountId").value(to))
				.andExpect(jsonPath("$[0].amount").value(200))
				.andExpect(jsonPath("$[1].type").value("DEPOSIT"));
	}

	@Test
	void insufficientBalanceChangesNothing() throws Exception {
		Fixture f = fundedPair();

		assertUnchanged(f, () -> transfer(f.owner, f.from, f.to, "1001").andExpect(status().isConflict()));
	}

	@Test
	void reservedAmountIsNotSpendable() throws Exception {
		Fixture f = fundedPair();
		jdbc.update("UPDATE accounts SET reserved_amount = 400 WHERE id = ?", f.from);

		getAccount(f.owner, f.from).andExpect(jsonPath("$.balance").value(1000))
				.andExpect(jsonPath("$.reservedAmount").value(400))
				.andExpect(jsonPath("$.availableBalance").value(600));
		assertUnchanged(f, () -> transfer(f.owner, f.from, f.to, "601").andExpect(status().isConflict()));
		transfer(f.owner, f.from, f.to, "600").andExpect(status().isCreated());
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "-1", "1.5", "null", "9223372036854775808" })
	void invalidAmountChangesNothing(String amount) throws Exception {
		Fixture f = fundedPair();

		assertUnchanged(f, () -> {
			transfer(f.owner, f.from, f.to, amount).andExpect(status().isBadRequest());
			deposit(f.owner, f.from, amount).andExpect(status().isBadRequest());
		});
	}

	@Test
	void selfTransferChangesNothing() throws Exception {
		Fixture f = fundedPair();

		assertUnchanged(f, () -> transfer(f.owner, f.from, f.from, "100").andExpect(status().isBadRequest()));
	}

	@Test
	void otherUsersAccountIsForbidden() throws Exception {
		Fixture f = fundedPair();
		long stranger = createUser();

		assertUnchanged(f, () -> {
			transfer(stranger, f.from, f.to, "100").andExpect(status().isForbidden());
			deposit(stranger, f.from, "100").andExpect(status().isForbidden());
			getAccount(stranger, f.from).andExpect(status().isForbidden());
			mvc.perform(get("/api/accounts/{id}/transactions", f.from).header("Authorization", TestAuth.bearer(stranger)))
					.andExpect(status().isForbidden());
		});
	}

	@Test
	void unknownTargetsAndMissingHeaderAreRejected() throws Exception {
		Fixture f = fundedPair();

		assertUnchanged(f, () -> {
			transfer(f.owner, f.from, Long.MAX_VALUE, "100").andExpect(status().isNotFound());
			mvc.perform(get("/api/accounts/{id}", f.from)).andExpect(status().isUnauthorized());
			// 서명은 유효하지만 존재하지 않는 사용자의 토큰
			mvc.perform(post("/api/accounts").header("Authorization", "Bearer " + tokens.issue(Long.MAX_VALUE)))
					.andExpect(status().isNotFound());
		});
	}

	@Test
	void duplicateEmailIsRejected() throws Exception {
		String body = "{\"email\":\"" + UUID.randomUUID() + "@test.local\",\"name\":\"t\",\"password\":\"password-1\"}";
		postJson("/api/users", null, body).andExpect(status().isCreated());
		postJson("/api/users", null, body).andExpect(status().isConflict());
	}

	@Test
	void receiverOverflowChangesNothing() throws Exception {
		Fixture f = fundedPair();
		jdbc.update("UPDATE accounts SET balance = ? WHERE id = ?", Long.MAX_VALUE, f.to);

		assertUnchanged(f, () -> transfer(f.owner, f.from, f.to, "1").andExpect(status().isConflict()));
	}

	@Test
	void historyIsPagedWithDefaultSizeTwentyAndMaxHundred() throws Exception {
		long user = createUser();
		long account = createAccount(user);
		List<Long> newestFirst = new ArrayList<>();
		for (int i = 0; i < 21; i++) {
			newestFirst.add(0, id(deposit(user, account, "1")));
		}

		assertThat(historyIds(user, account, "")).isEqualTo(newestFirst.subList(0, 20));
		assertThat(historyIds(user, account, "?page=1")).isEqualTo(newestFirst.subList(20, 21));
		assertThat(historyIds(user, account, "?page=2")).isEmpty();
		assertThat(historyIds(user, account, "?size=1")).isEqualTo(newestFirst.subList(0, 1));
		assertThat(historyIds(user, account, "?size=100")).isEqualTo(newestFirst);
		assertThat(historyIds(user, account, "?page=" + Integer.MAX_VALUE / 100 + "&size=100")).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "page=-1", "size=0", "size=-1", "size=101", "page=2147483647&size=100", "size=abc" })
	void invalidPageRequestIsRejected(String query) throws Exception {
		long user = createUser();
		long account = createAccount(user);

		mvc.perform(get("/api/accounts/" + account + "/transactions?" + query).header("Authorization", TestAuth.bearer(user)))
				.andExpect(status().isBadRequest());
	}

	@Test
	void historyOrdersByCreatedAtThenIdAcrossPages() throws Exception {
		long user = createUser();
		long account = createAccount(user);
		long first = id(deposit(user, account, "1"));
		long second = id(deposit(user, account, "1"));
		long third = id(deposit(user, account, "1"));
		long fourth = id(deposit(user, account, "1"));
		jdbc.update("UPDATE transactions SET created_at = '2026-01-01 00:00:00' WHERE to_account_id = ?", account);
		// id가 가장 작아도 시각이 늦으면 먼저 나와야 한다.
		jdbc.update("UPDATE transactions SET created_at = '2026-01-02 00:00:00' WHERE id = ?", first);

		assertThat(historyIds(user, account, "?size=2")).containsExactly(first, fourth);
		assertThat(historyIds(user, account, "?page=1&size=2")).containsExactly(third, second);
	}

	@Test
	void depositOverflowChangesNothing() throws Exception {
		Fixture f = fundedPair();
		jdbc.update("UPDATE accounts SET balance = ? WHERE id = ?", Long.MAX_VALUE, f.from);

		assertUnchanged(f, () -> deposit(f.owner, f.from, "1").andExpect(status().isConflict()));
	}

	@Test
	void failureWhileWritingSecondLedgerEntryRollsBackEverything() throws Exception {
		Fixture f = fundedPair();

		assertUnchanged(f, () -> {
			failOnSecondLedgerSave();
			assertThatThrownBy(() -> transfer(f.owner, f.from, f.to, "100")).hasRootCauseMessage("injected");
		});
	}

	@Test
	void depositFailureWhileWritingSecondLedgerEntryRollsBackEverything() throws Exception {
		Fixture f = fundedPair();

		assertUnchanged(f, () -> {
			failOnSecondLedgerSave();
			assertThatThrownBy(() -> deposit(f.owner, f.from, "100")).hasRootCauseMessage("injected");
		});
	}

	private void failOnSecondLedgerSave() {
		var saves = new AtomicInteger();
		var realCall = mockingDetails(ledgerEntries).getMockCreationSettings().getDefaultAnswer();
		doAnswer(invocation -> {
			if (saves.incrementAndGet() == 2) {
				throw new IllegalStateException("injected");
			}
			return realCall.answer(invocation);
		}).when(ledgerEntries).save(any());
	}

	private List<Long> historyIds(long user, long account, String query) throws Exception {
		String body = mvc.perform(get("/api/accounts/" + account + "/transactions" + query).header("Authorization", TestAuth.bearer(user)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		List<Number> ids = JsonPath.read(body, "$[*].id");
		return ids.stream().map(Number::longValue).toList();
	}

	record Fixture(long owner, long from, long to) {
	}

	interface Action {
		void run() throws Exception;
	}

	private Fixture fundedPair() throws Exception {
		long owner = createUser();
		long from = createAccount(owner);
		long to = createAccount(createUser());
		deposit(owner, from, "1000").andExpect(status().isCreated());
		return new Fixture(owner, from, to);
	}

	private void assertUnchanged(Fixture f, Action action) throws Exception {
		List<Object> before = snapshot(f);
		action.run();
		assertThat(snapshot(f)).isEqualTo(before);
	}

	private List<Object> snapshot(Fixture f) {
		return List.of(balance(f.from), balance(f.to),
				jdbc.queryForObject("SELECT COUNT(*) FROM transactions", Long.class),
				jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries", Long.class));
	}

	private long balance(long account) {
		return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, account);
	}

	private long ledgerBalance(long account) {
		return jdbc.queryForObject("""
				SELECT COALESCE(SUM(CASE entry_type WHEN 'CREDIT' THEN amount ELSE -amount END), 0)
				FROM ledger_entries WHERE account_id = ?""", Long.class, account);
	}

	/** 해당 계좌가 관련된 거래의 모든 분개를 기록 순서대로 반환한다. */
	private List<String> entries(long account) {
		return jdbc.queryForList("""
				SELECT t.type, l.account_code, l.account_id, l.entry_type, l.amount
				FROM ledger_entries l JOIN transactions t ON t.id = l.transaction_id
				WHERE t.from_account_id = ? OR t.to_account_id = ?
				ORDER BY t.id, l.entry_type = 'CREDIT'""", account, account).stream()
				.map((Map<String, Object> r) -> r.get("type") + ":" + r.get("account_code") + ":"
						+ r.get("account_id") + ":" + r.get("entry_type") + ":" + r.get("amount"))
				.toList();
	}

	private long createUser() throws Exception {
		return TestAuth.register(mvc);
	}

	private long createAccount(long user) throws Exception {
		return id(postJson("/api/accounts", user, ""));
	}

	private long id(ResultActions result) throws Exception {
		String body = result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(body, "$.id")).longValue();
	}

	private ResultActions getAccount(long user, long account) throws Exception {
		return mvc.perform(get("/api/accounts/{id}", account).header("Authorization", TestAuth.bearer(user)));
	}

	private ResultActions deposit(long user, long account, String amount) throws Exception {
		return mvc.perform(post("/api/accounts/" + account + "/deposits").contentType(MediaType.APPLICATION_JSON)
				.header("Authorization", TestAuth.bearer(user)).header("Idempotency-Key", UUID.randomUUID().toString())
				.content("{\"amount\":" + amount + "}"));
	}

	private ResultActions transfer(long user, long from, long to, String amount) throws Exception {
		return mvc.perform(post("/api/transfers/internal").contentType(MediaType.APPLICATION_JSON)
				.header("Authorization", TestAuth.bearer(user)).header("Idempotency-Key", UUID.randomUUID().toString())
				.content("{\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":" + amount + "}"));
	}

	private ResultActions postJson(String url, Long user, String body) throws Exception {
		var request = post(url).contentType(MediaType.APPLICATION_JSON).content(body);
		if (user != null) {
			request.header("Authorization", TestAuth.bearer(user));
		}
		return mvc.perform(request);
	}
}
