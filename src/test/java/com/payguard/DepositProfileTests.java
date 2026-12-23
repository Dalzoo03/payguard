package com.payguard;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

class DepositProfileTests {

	@Nested
	@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest(properties = "payguard.jwt.secret=prod-profile-test-secret-0123456789abcdef")
	@AutoConfigureMockMvc
	@ActiveProfiles("prod")
	class Prod {

		@Autowired MockMvc mvc;

		@Test
		void depositEndpointIsDisabled() throws Exception {
			long user = createUser(mvc);
			long account = createAccount(mvc, user);

			deposit(mvc, user, account).andExpect(status().isNotFound());

			mvc.perform(get("/api/accounts/{id}", account).header("Authorization", TestAuth.bearer(user)))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.balance").value(0));
			mvc.perform(get("/api/accounts/{id}/transactions", account).header("Authorization", TestAuth.bearer(user)))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.length()").value(0));
		}
	}

	@Nested
	@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest
	@AutoConfigureMockMvc
	@ActiveProfiles("test")
	class TestProfile {

		@Autowired MockMvc mvc;

		@Test
		void depositEndpointIsEnabled() throws Exception {
			long user = createUser(mvc);

			deposit(mvc, user, createAccount(mvc, user)).andExpect(status().isCreated());
		}
	}

	private static long createUser(MockMvc mvc) throws Exception {
		return TestAuth.register(mvc);
	}

	private static long createAccount(MockMvc mvc, long user) throws Exception {
		return id(mvc.perform(post("/api/accounts").header("Authorization", TestAuth.bearer(user))));
	}

	private static ResultActions deposit(MockMvc mvc, long user, long account) throws Exception {
		return mvc.perform(post("/api/accounts/{id}/deposits", account).header("Authorization", TestAuth.bearer(user))
				.header("Idempotency-Key", UUID.randomUUID().toString())
				.contentType(MediaType.APPLICATION_JSON).content("{\"amount\":100}"));
	}

	private static long id(ResultActions result) throws Exception {
		String body = result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		Number id = JsonPath.read(body, "$.id");
		return id.longValue();
	}
}
