package com.payguard.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.function.Supplier;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

/**
 * Idempotency-Key 정책.
 * <ul>
 * <li>키 행 INSERT, 자금 이동, 응답 저장을 하나의 DB 트랜잭션으로 처리한다. 같은 키의 동시 요청은 UNIQUE 인덱스에서
 * 대기하다 먼저 커밋된 요청의 키와 충돌하므로 자금 이동은 한 번만 일어난다.</li>
 * <li>같은 사용자·같은 요청 해시로 다시 오면 저장된 상태 코드와 본문을 그대로 돌려준다.</li>
 * <li>사용자나 요청 해시가 다르면 409를 반환한다.</li>
 * <li>처리 중 실패(잔액 부족 등)하면 키도 함께 롤백되어 저장되지 않으므로 같은 키로 재시도할 수 있다.</li>
 * </ul>
 */
@Service
public class IdempotencyService {

	public static final String HEADER = "Idempotency-Key";
	private static final int MAX_KEY_LENGTH = 100;
	private static final Duration TTL = Duration.ofHours(24);

	private final IdempotencyKeyRepository keys;
	private final TransactionTemplate tx;
	private final TransactionTemplate readTx;
	private final ObjectMapper json;

	IdempotencyService(IdempotencyKeyRepository keys, PlatformTransactionManager txManager, ObjectMapper json) {
		this.keys = keys;
		this.tx = new TransactionTemplate(txManager);
		this.readTx = new TransactionTemplate(txManager);
		this.readTx.setReadOnly(true);
		this.json = json;
	}

	/**
	 * @param request 요청 해시 계산에 쓰는 엔드포인트·대상·본문 값. 순서가 고정된 문자열 표현을 사용한다.
	 * @param action  같은 트랜잭션 안에서 실행할 자금 이동. 성공 시 응답 본문 객체를 반환한다.
	 */
	public ResponseEntity<String> execute(String key, long userId, String request, HttpStatus successStatus,
			Supplier<Object> action) {
		if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					HEADER + " 헤더는 1~" + MAX_KEY_LENGTH + "자로 필요합니다.");
		}
		String hash = sha256(userId + "\n" + request);
		try {
			return tx.execute(status -> {
				IdempotencyKey row = keys.saveAndFlush(
						new IdempotencyKey(key, userId, hash, Instant.now().plus(TTL)));
				String body = json.writeValueAsString(action.get());
				row.complete(successStatus.value(), body);
				return toResponse(successStatus.value(), body);
			});
		}
		catch (DataIntegrityViolationException duplicate) {
			return replay(key, userId, hash);
		}
	}

	private ResponseEntity<String> replay(String key, long userId, String hash) {
		IdempotencyKey saved = readTx.execute(status -> keys.findByKey(key).orElse(null));
		if (saved == null) {
			// 키가 아닌 다른 제약 위반이거나 먼저 온 요청이 롤백된 경우다.
			throw new ResponseStatusException(HttpStatus.CONFLICT, "요청을 처리하지 못했습니다. 다시 시도해 주세요.");
		}
		if (!saved.matches(userId, hash)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 다른 요청에 사용된 " + HEADER + "입니다.");
		}
		return toResponse(saved.getResponseStatus(), saved.getResponseBody());
	}

	private static ResponseEntity<String> toResponse(int status, String body) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
	}

	private static String sha256(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
