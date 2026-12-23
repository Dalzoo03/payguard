package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.payguard.external.OutboxWorker;
import com.payguard.transaction.MoneyTransactionRepository;

/** 거래내역 Redis 캐시: 히트, 커밋 후 무효화, 소유권 검증 순서. */
@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest
@AutoConfigureMockMvc
class TransactionHistoryCacheTests {

	@Autowired MockMvc mvc;
	@Autowired StringRedisTemplate redis;
	@Autowired OutboxWorker worker;
	@MockitoSpyBean MoneyTransactionRepository transactions;

	@Test
	void secondReadIsServedFromCache() throws Exception {
		long user = TestAuth.register(mvc);
		long account = createAccount(user);
		deposit(user, account, 1000).andExpect(status().isCreated());
		clearInvocations(transactions);

		String first = history(user, account).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		String second = history(user, account).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(second).isEqualTo(first);
		assertThat(ids(first)).hasSize(1);
		verify(transactions, times(1)).findHistory(anyLong(), any(Pageable.class));
		assertThat(redis.keys("payguard:tx-history:" + account + ":v*")).isNotEmpty();
	}

	@Test
	void depositTransferAndExternalConfirmInvalidateAfterCommit() throws Exception {
		long alice = TestAuth.register(mvc);
		long bob = TestAuth.register(mvc);
		long from = createAccount(alice);
		long to = createAccount(bob);
		deposit(alice, from, 10_000).andExpect(status().isCreated());
		assertThat(ids(body(history(alice, from)))).hasSize(1);
		assertThat(ids(body(history(bob, to)))).isEmpty();

		deposit(alice, from, 500).andExpect(status().isCreated());
		assertThat(ids(body(history(alice, from)))).hasSize(2);

		transfer(alice, from, to, 3000).andExpect(status().isCreated());
		assertThat(ids(body(history(alice, from)))).hasSize(3);
		assertThat(ids(body(history(bob, to)))).hasSize(1);

		String ext = mvc.perform(post("/api/transfers/external").contentType(MediaType.APPLICATION_JSON)
				.header("Authorization", TestAuth.bearer(alice)).header("Idempotency-Key", key())
				.content("{\"fromAccountId\":" + from
						+ ",\"toBankCode\":\"088\",\"toAccountNumber\":\"12345678901\",\"amount\":1000}"))
				.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
		long extId = ((Number) JsonPath.read(ext, "$.id")).longValue();
		String pending = body(history(alice, from));
		assertThat(ids(pending)).hasSize(4);
		assertThat((List<String>) JsonPath.read(pending, "$[?(@.id==" + extId + ")].status")).containsExactly("PENDING_EXTERNAL");

		worker.processDue();
		assertThat((List<String>) JsonPath.read(body(history(alice, from)), "$[?(@.id==" + extId + ")].status"))
				.containsExactly("COMPLETED");
	}

	@Test
	void ownershipIsCheckedBeforeCache() throws Exception {
		long owner = TestAuth.register(mvc);
		long other = TestAuth.register(mvc);
		long account = createAccount(owner);
		deposit(owner, account, 1000).andExpect(status().isCreated());
		history(owner, account).andExpect(status().isOk());

		history(other, account).andExpect(status().is4xxClientError());
	}

	private String body(ResultActions r) throws Exception {
		return r.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	private static List<Integer> ids(String json) {
		return JsonPath.read(json, "$[*].id");
	}

	private ResultActions history(long user, long account) throws Exception {
		return mvc.perform(get("/api/accounts/{id}/transactions", account).header("Authorization", TestAuth.bearer(user)));
	}

	private long createAccount(long user) throws Exception {
		String b = mvc.perform(post("/api/accounts").header("Authorization", TestAuth.bearer(user)))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(b, "$.id")).longValue();
	}

	private ResultActions deposit(long user, long account, long amount) throws Exception {
		return mvc.perform(post("/api/accounts/" + account + "/deposits").contentType(MediaType.APPLICATION_JSON)
				.header("Authorization", TestAuth.bearer(user)).header("Idempotency-Key", key())
				.content("{\"amount\":" + amount + "}"));
	}

	private ResultActions transfer(long user, long from, long to, long amount) throws Exception {
		return mvc.perform(post("/api/transfers/internal").contentType(MediaType.APPLICATION_JSON)
				.header("Authorization", TestAuth.bearer(user)).header("Idempotency-Key", key())
				.content("{\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":" + amount + "}"));
	}

	private static String key() {
		return UUID.randomUUID().toString();
	}
}
