package com.payguard.transaction;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import tools.jackson.databind.ObjectMapper;

/**
 * 계좌별 거래내역 조회 캐시(Redis).
 * <ul>
 * <li>키: {@code payguard:tx-history:{accountId}:v{version}:{page}:{size}}, TTL 60초.</li>
 * <li>무효화: 계좌별 버전 키를 INCR 한다. 이전 버전 키는 더 이상 읽히지 않고 TTL로 사라진다.
 * 조회는 DB 조회 전에 버전을 읽으므로, 무효화 직전에 읽은 오래된 결과는 옛 버전 키에만 저장된다.</li>
 * <li>무효화는 DB 트랜잭션 커밋 이후(afterCommit)에 실행한다. 롤백되면 무효화하지 않는다.</li>
 * <li>Fail-Open: Redis 조회·저장·무효화 중 예외가 나면 로그만 남기고 DB 결과로 응답한다.
 * Redis 장애 중 무효화가 누락되면 최대 TTL(60초)까지 이전 내역이 보일 수 있다.</li>
 * </ul>
 * {@code payguard.cache.tx-history.enabled=false}이면 Redis를 전혀 호출하지 않고 DB로 바로 조회한다(비교 실측용).
 * 소유권 검증은 호출자가 이 캐시를 쓰기 전에 수행해야 한다.
 */
@Component
public class TransactionHistoryCache {

	private static final Logger log = LoggerFactory.getLogger(TransactionHistoryCache.class);
	static final Duration TTL = Duration.ofSeconds(60);
	private static final String PREFIX = "payguard:tx-history:";

	private final StringRedisTemplate redis;
	private final ObjectMapper json;
	private final boolean enabled;

	TransactionHistoryCache(StringRedisTemplate redis, ObjectMapper json,
			@Value("${payguard.cache.tx-history.enabled:true}") boolean enabled) {
		this.redis = redis;
		this.json = json;
		this.enabled = enabled;
	}

	List<TransactionResponse> get(long accountId, int page, int size, Supplier<List<TransactionResponse>> db) {
		if (!enabled) {
			return db.get();
		}
		String key;
		try {
			String version = redis.opsForValue().get(versionKey(accountId));
			key = PREFIX + accountId + ":v" + (version == null ? "0" : version) + ":" + page + ":" + size;
			String cached = redis.opsForValue().get(key);
			if (cached != null) {
				return Arrays.asList(json.readValue(cached, TransactionResponse[].class));
			}
		}
		catch (RuntimeException e) {
			log.warn("거래내역 캐시 조회 실패, DB로 폴백합니다. accountId={} cause={}", accountId, e.toString());
			return db.get();
		}
		List<TransactionResponse> result = db.get();
		try {
			redis.opsForValue().set(key, json.writeValueAsString(result), TTL);
		}
		catch (RuntimeException e) {
			log.warn("거래내역 캐시 저장 실패. accountId={} cause={}", accountId, e.toString());
		}
		return result;
	}

	/** 현재 트랜잭션이 커밋된 뒤 계좌들의 거래내역 캐시를 무효화한다. 트랜잭션 밖이면 즉시 실행한다. */
	public void evictAfterCommit(long... accountIds) {
		if (!enabled) {
			return;
		}
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			evict(accountIds);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				evict(accountIds);
			}
		});
	}

	private void evict(long... accountIds) {
		for (long accountId : accountIds) {
			try {
				redis.opsForValue().increment(versionKey(accountId));
			}
			catch (RuntimeException e) {
				// 본 트랜잭션은 이미 커밋됐다. 실패를 전파하지 않고 TTL 만료에 맡긴다.
				log.warn("거래내역 캐시 무효화 실패. accountId={} cause={}", accountId, e.toString());
			}
		}
	}

	private static String versionKey(long accountId) {
		return PREFIX + accountId + ":ver";
	}
}
