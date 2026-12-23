package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.payguard.auth.JwtTokenProvider;

@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthTests {

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired JwtTokenProvider tokens;
	@Value("${payguard.jwt.secret}") String secret;

	@Test
	void registerStoresBcryptHashAndLoginIssuesBearerToken() throws Exception {
		String email = email();
		long id = id(register(email, "correct-horse-1").andExpect(status().isCreated())
				.andExpect(jsonPath("$.password").doesNotExist()));

		String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, id);
		assertThat(hash).startsWith("$2").doesNotContain("correct-horse-1");

		String body = login(email, "correct-horse-1").andExpect(status().isOk())
				.andExpect(jsonPath("$.tokenType").value("Bearer"))
				.andExpect(jsonPath("$.expiresIn").value(1800))
				.andReturn().getResponse().getContentAsString();
		String token = JsonPath.read(body, "$.accessToken");
		assertThat(tokens.verify(token)).isEqualTo(id);

		mvc.perform(post("/api/accounts").header("Authorization", "Bearer " + token))
				.andExpect(status().isCreated());
	}

	@Test
	void invalidRegistrationIsRejected() throws Exception {
		register(email(), "short").andExpect(status().isBadRequest());
		register(email(), null).andExpect(status().isBadRequest());
		register(email(), "가".repeat(25)).andExpect(status().isBadRequest());
	}

	@Test
	void wrongPasswordOrUnknownEmailIsUnauthorized() throws Exception {
		String email = email();
		register(email, "correct-horse-1").andExpect(status().isCreated());

		login(email, "wrong-password-1").andExpect(status().isUnauthorized());
		login(email(), "correct-horse-1").andExpect(status().isUnauthorized());
	}

	@Test
	void missingMalformedForgedOrExpiredTokenIsUnauthorized() throws Exception {
		long user = TestAuth.register(mvc);
		String valid = TestAuth.bearer(user).substring("Bearer ".length());
		String[] parts = valid.split("\\.");
		Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();

		String otherKeyToken = new JwtTokenProvider("another-secret-another-secret-another-secret",
				Duration.ofMinutes(30), Clock.systemUTC()).issue(user);
		String tamperedPayload = parts[0] + "."
				+ enc.encodeToString(("{\"sub\":\"" + (user + 1) + "\",\"iat\":0,\"exp\":9999999999}").getBytes())
				+ "." + parts[2];
		String algNone = enc.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes()) + "." + parts[1] + ".";
		String expired = new JwtTokenProvider(secret, Duration.ofMinutes(30),
				Clock.fixed(Instant.now().minus(Duration.ofHours(1)), ZoneOffset.UTC)).issue(user);

		mvc.perform(post("/api/accounts")).andExpect(status().isUnauthorized());
		for (String header : new String[] { "Bearer", "Bearer ", "Basic " + valid, valid, "Bearer not-a-jwt",
				"Bearer a.b.c", "Bearer " + otherKeyToken, "Bearer " + tamperedPayload, "Bearer " + algNone,
				"Bearer " + expired }) {
			mvc.perform(post("/api/accounts").header("Authorization", header))
					.andExpect(status().isUnauthorized());
		}
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE user_id = ?", Long.class, user))
				.isZero();
	}

	@Test
	void anotherUsersTokenIsForbiddenOnEveryAccountApi() throws Exception {
		long owner = TestAuth.register(mvc);
		long stranger = TestAuth.register(mvc);
		long account = id(mvc.perform(post("/api/accounts").header("Authorization", TestAuth.bearer(owner))));
		long target = id(mvc.perform(post("/api/accounts").header("Authorization", TestAuth.bearer(stranger))));
		String auth = TestAuth.bearer(stranger);

		mvc.perform(get("/api/accounts/{id}", account).header("Authorization", auth))
				.andExpect(status().isForbidden());
		mvc.perform(get("/api/accounts/{id}/transactions", account).header("Authorization", auth))
				.andExpect(status().isForbidden());
		postJson("/api/accounts/" + account + "/deposits", auth, "{\"amount\":100}")
				.andExpect(status().isForbidden());
		postJson("/api/transfers/internal", auth,
				"{\"fromAccountId\":" + account + ",\"toAccountId\":" + target + ",\"amount\":1}")
				.andExpect(status().isForbidden());
		postJson("/api/transfers/external", auth, "{\"fromAccountId\":" + account
				+ ",\"toBankCode\":\"088\",\"toAccountNumber\":\"12345678901\",\"amount\":1}")
				.andExpect(status().isForbidden());
	}

	@Test
	void publicEndpointsNeedNoToken() throws Exception {
		mvc.perform(get("/actuator/health")).andExpect(status().isOk());
		mvc.perform(post("/api/admin/settlements/run?date=1980-01-01")).andExpect(status().isOk());
	}

	private ResultActions postJson(String url, String auth, String body) throws Exception {
		return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).header("Authorization", auth)
				.header("Idempotency-Key", UUID.randomUUID().toString()).content(body));
	}

	private ResultActions register(String email, String password) throws Exception {
		String pw = password == null ? "" : ",\"password\":\"" + password + "\"";
		return mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"name\":\"t\"" + pw + "}"));
	}

	private ResultActions login(String email, String password) throws Exception {
		return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
	}

	private static String email() {
		return UUID.randomUUID() + "@test.local";
	}

	private static long id(ResultActions result) throws Exception {
		String body = result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return ((Number) JsonPath.read(body, "$.id")).longValue();
	}
}
