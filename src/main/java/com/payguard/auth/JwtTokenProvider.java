package com.payguard.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * HS256 JWT 발급·검증. 헤더는 고정값만 허용해 alg 변조(none 등)를 막고, 서명은 상수 시간으로 비교한다.
 * 서명 키와 토큰은 로그나 예외 메시지에 남기지 않는다.
 */
@Component
public class JwtTokenProvider {

	private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
	private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
	private static final String HEADER = ENCODER
			.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
	private static final int MIN_SECRET_BYTES = 32;

	private final SecretKeySpec key;
	private final Duration ttl;
	private final Clock clock;
	private final ObjectMapper json = new ObjectMapper();

	@Autowired
	JwtTokenProvider(@Value("${payguard.jwt.secret}") String secret, @Value("${payguard.jwt.ttl}") Duration ttl) {
		this(secret, ttl, Clock.systemUTC());
	}

	public JwtTokenProvider(String secret, Duration ttl, Clock clock) {
		byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
		if (bytes.length < MIN_SECRET_BYTES) {
			throw new IllegalStateException("payguard.jwt.secret은 32바이트 이상이어야 합니다.");
		}
		if (ttl.isNegative() || ttl.isZero()) {
			throw new IllegalStateException("payguard.jwt.ttl은 양수여야 합니다.");
		}
		this.key = new SecretKeySpec(bytes, "HmacSHA256");
		this.ttl = ttl;
		this.clock = clock;
	}

	public long expiresInSeconds() {
		return ttl.toSeconds();
	}

	public String issue(long userId) {
		long now = clock.instant().getEpochSecond();
		String payload = "{\"sub\":\"" + userId + "\",\"iat\":" + now + ",\"exp\":" + (now + ttl.toSeconds()) + "}";
		String unsigned = HEADER + "." + ENCODER.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
		return unsigned + "." + ENCODER.encodeToString(sign(unsigned));
	}

	/** 서명·만료를 검증하고 사용자 ID를 돌려준다. 실패 원인은 구분하지 않는다. */
	public long verify(String token) {
		String[] parts = token.split("\\.", -1);
		if (parts.length != 3 || !HEADER.equals(parts[0])) {
			throw new InvalidTokenException();
		}
		try {
			byte[] signature = DECODER.decode(parts[2]);
			if (!MessageDigest.isEqual(sign(parts[0] + "." + parts[1]), signature)) {
				throw new InvalidTokenException();
			}
			JsonNode claims = json.readTree(DECODER.decode(parts[1]));
			JsonNode exp = claims.get("exp");
			JsonNode sub = claims.get("sub");
			if (exp == null || !exp.isIntegralNumber() || sub == null || !sub.isString()) {
				throw new InvalidTokenException();
			}
			if (clock.instant().getEpochSecond() >= exp.asLong()) {
				throw new InvalidTokenException();
			}
			return Long.parseLong(sub.asString());
		}
		catch (IllegalArgumentException | tools.jackson.core.JacksonException e) {
			throw new InvalidTokenException();
		}
	}

	private byte[] sign(String data) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(key);
			return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256을 사용할 수 없습니다.", e);
		}
	}

	public static class InvalidTokenException extends RuntimeException {

		InvalidTokenException() {
			super("유효하지 않은 토큰입니다.", null, false, false);
		}
	}
}
