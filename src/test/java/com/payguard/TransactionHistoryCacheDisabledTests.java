package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;

/** 캐시를 끄면 거래내역 조회·무효화가 Redis를 전혀 호출하지 않고 DB 결과로 응답한다. */
@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest(properties = "payguard.cache.tx-history.enabled=false")
@AutoConfigureMockMvc
class TransactionHistoryCacheDisabledTests {

	@Autowired MockMvc mvc;
	@MockitoBean StringRedisTemplate redis;

	@Test
	void historyIsReadFromDbWithoutRedis() throws Exception {
		long user = TestAuth.register(mvc);
		String acc = mvc.perform(post("/api/accounts").header("Authorization", TestAuth.bearer(user)))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		long account = ((Number) JsonPath.read(acc, "$.id")).longValue();

		for (int amount : new int[] { 1000, 2000 }) {
			mvc.perform(post("/api/accounts/" + account + "/deposits").contentType(MediaType.APPLICATION_JSON)
					.header("Authorization", TestAuth.bearer(user)).header("Idempotency-Key", UUID.randomUUID().toString())
					.content("{\"amount\":" + amount + "}")).andExpect(status().isCreated());
		}
		String body = mvc.perform(get("/api/accounts/{id}/transactions", account).header("Authorization", TestAuth.bearer(user)))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat((List<Integer>) JsonPath.read(body, "$[*].id")).hasSize(2);
		verifyNoInteractions(redis);
	}
}
