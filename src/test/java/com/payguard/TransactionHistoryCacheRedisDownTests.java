package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

/** Redis의 모든 호출이 연결 오류를 던져도 조회는 DB로 폴백하고 충전·송금은 정상 커밋된다. */
@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest
@AutoConfigureMockMvc
class TransactionHistoryCacheRedisDownTests {

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@MockitoBean StringRedisTemplate redis;

	@BeforeEach
	void redisDown() {
		when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Redis down (test)"));
	}

	@Test
	void historyFallsBackToDbAndMoneyMovementStillCommits() throws Exception {
		long alice = TestAuth.register(mvc);
		long bob = TestAuth.register(mvc);
		long from = createAccount(alice);
		long to = createAccount(bob);

		post(alice, "/api/accounts/" + from + "/deposits", "{\"amount\":10000}").andExpect(status().isCreated());
		assertThat(ids(history(alice, from))).hasSize(1);

		post(alice, "/api/transfers/internal",
				"{\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":3000}")
				.andExpect(status().isCreated());
		assertThat(ids(history(alice, from))).hasSize(2);
		assertThat(ids(history(bob, to))).hasSize(1);

		assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, from)).isEqualTo(7000);
		assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, to)).isEqualTo(3000);
	}

	private List<Integer> ids(String json) {
		return JsonPath.read(json, "$[*].id");
	}

	private String history(long user, long account) throws Exception {
		return mvc.perform(get("/api/accounts/{id}/transactions", account).header("Authorization", TestAuth.bearer(user)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	private long createAccount(long user) throws Exception {
		String b = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/accounts")
				.header("Authorization", TestAuth.bearer(user))).andExpect(status().isCreated()).andReturn()
				.getResponse().getContentAsString();
		return ((Number) JsonPath.read(b, "$.id")).longValue();
	}

	private ResultActions post(long user, String url, String body) throws Exception {
		return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url)
				.contentType(MediaType.APPLICATION_JSON).header("Authorization", TestAuth.bearer(user))
				.header("Idempotency-Key", UUID.randomUUID().toString()).content(body));
	}
}
