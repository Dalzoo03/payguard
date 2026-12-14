package com.payguard.bank;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 메모리 기반 모의 은행. 실제 은행 연동 전까지 사용하며, 테스트는 참조 ID별로 장애 시나리오를 주입한다.
 * 기본 동작은 즉시 성공이다. 앱을 재시작하면 기록이 사라진다.
 * {@code payguard.bank.mode=http}이면 대신 {@link HttpBankClient}가 독립 모의 은행 서버를 호출한다.
 */
@Component
@ConditionalOnProperty(name = "payguard.bank.mode", havingValue = "in-memory", matchIfMissing = true)
public class MockBankClient implements BankClient {

	public enum SendScenario {
		/** 송금 실행 후 SUCCESS 응답. */
		SUCCESS,
		/** 송금은 실행됐지만 응답이 유실된다(타임아웃). */
		SUCCESS_RESPONSE_LOST,
		/** 은행이 송금을 거절해 FAILED로 확정한다. */
		FAILED,
		/** 요청이 은행에 도달하지 못하고 타임아웃된다. 이후 조회 결과는 NOT_FOUND다. */
		TIMEOUT_NOT_RECEIVED,
		/** 접수만 되고 결과가 계속 PENDING이다. */
		ACCEPTED_PENDING
	}

	public enum StatusScenario {
		/** 기록된 결과를 그대로 돌려준다(없으면 NOT_FOUND). */
		ACTUAL,
		/** 조회 요청도 타임아웃된다. */
		TIMEOUT
	}

	private final Map<String, BankTransferStatus> transfers = new ConcurrentHashMap<>();
	private final Map<String, AtomicInteger> executions = new ConcurrentHashMap<>();
	private final Map<String, SendScenario> sendScenarios = new ConcurrentHashMap<>();
	private final Map<String, StatusScenario> statusScenarios = new ConcurrentHashMap<>();

	@Override
	public BankTransferStatus sendTransfer(String externalReferenceId, String toBankCode, String toAccountNumber,
			long amount) {
		SendScenario scenario = sendScenarios.getOrDefault(externalReferenceId, SendScenario.SUCCESS);
		boolean[] executedNow = { false };
		// 참조 ID별 기록·실행을 compute 하나로 원자 처리한다. 같은 ID의 동시 요청은 여기서 직렬화되어 한 번만 실행된다.
		// 미도달 타임아웃은 compute 안에서 예외를 던지므로 아무것도 기록되지 않는다.
		BankTransferStatus result = transfers.compute(externalReferenceId, (id, existing) -> {
			if (existing != null) {
				return existing;
			}
			return switch (scenario) {
				case TIMEOUT_NOT_RECEIVED -> throw new BankCommunicationException("은행 응답 시간 초과");
				case FAILED -> BankTransferStatus.FAILED;
				case ACCEPTED_PENDING -> BankTransferStatus.PENDING;
				case SUCCESS, SUCCESS_RESPONSE_LOST -> {
					executions.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
					executedNow[0] = true;
					yield BankTransferStatus.SUCCESS;
				}
			};
		});
		if (executedNow[0] && scenario == SendScenario.SUCCESS_RESPONSE_LOST) {
			throw new BankCommunicationException("은행 응답 시간 초과");
		}
		return result;
	}

	@Override
	public BankTransferStatus getTransferStatus(String externalReferenceId) {
		if (statusScenarios.getOrDefault(externalReferenceId, StatusScenario.ACTUAL) == StatusScenario.TIMEOUT) {
			throw new BankCommunicationException("은행 조회 응답 시간 초과");
		}
		return transfers.getOrDefault(externalReferenceId, BankTransferStatus.NOT_FOUND);
	}

	public void onSend(String externalReferenceId, SendScenario scenario) {
		sendScenarios.put(externalReferenceId, scenario);
	}

	public void onStatus(String externalReferenceId, StatusScenario scenario) {
		statusScenarios.put(externalReferenceId, scenario);
	}

	/** 은행 밖(다른 경로)에서 이미 처리된 송금을 흉내 낸다. 재시작 복구 시나리오용. */
	public void recordSuccess(String externalReferenceId) {
		transfers.put(externalReferenceId, BankTransferStatus.SUCCESS);
		executions.computeIfAbsent(externalReferenceId, k -> new AtomicInteger()).incrementAndGet();
	}

	/** 실제로 돈이 나간 송금 실행 횟수. */
	public int executionCount(String externalReferenceId) {
		AtomicInteger count = executions.get(externalReferenceId);
		return count == null ? 0 : count.get();
	}
}
