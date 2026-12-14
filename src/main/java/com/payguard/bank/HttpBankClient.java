package com.payguard.bank;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 독립 프로세스로 뜬 모의 은행 서버(mock-bank/server.py)를 HTTP로 호출한다. 앱이 강제 종료돼도 은행 기록은 남으므로
 * 실제 프로세스 kill 복구 실험에 쓴다. 연결·응답 타임아웃과 통신 오류는 모두 {@link BankCommunicationException}으로 바꾼다.
 */
@Component
@ConditionalOnProperty(name = "payguard.bank.mode", havingValue = "http")
public class HttpBankClient implements BankClient {

	record TransferRequest(String externalReferenceId, String toBankCode, String toAccountNumber, long amount) {
	}

	record TransferResult(String externalReferenceId, String status, int executionCount) {
	}

	private final RestClient client;

	HttpBankClient(@Value("${payguard.bank.base-url}") String baseUrl,
			@Value("${payguard.bank.timeout:2s}") Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
	}

	@Override
	public BankTransferStatus sendTransfer(String externalReferenceId, String toBankCode, String toAccountNumber,
			long amount) {
		return call(() -> client.post().uri("/transfers").contentType(MediaType.APPLICATION_JSON)
			.body(new TransferRequest(externalReferenceId, toBankCode, toAccountNumber, amount))
			.retrieve().body(TransferResult.class));
	}

	@Override
	public BankTransferStatus getTransferStatus(String externalReferenceId) {
		return call(() -> client.get().uri("/transfers/{id}", externalReferenceId)
			.retrieve().body(TransferResult.class));
	}

	/** 은행에서 성공으로 기록된 참조 ID 목록(대사 확인용). */
	public List<String> findAllSucceeded() {
		try {
			Map<?, ?> body = client.get().uri("/transfers/succeeded").retrieve().body(Map.class);
			if (body == null || !(body.get("transfers") instanceof List<?> items)) {
				throw new BankCommunicationException("은행 응답 형식 오류");
			}
			return items.stream().map(i -> String.valueOf(((Map<?, ?>) i).get("externalReferenceId"))).toList();
		}
		catch (RestClientException e) {
			throw new BankCommunicationException("은행 통신 오류: " + e.getClass().getSimpleName());
		}
	}

	private BankTransferStatus call(java.util.function.Supplier<TransferResult> request) {
		TransferResult result;
		try {
			result = request.get();
		}
		catch (RestClientException e) {
			throw new BankCommunicationException("은행 통신 오류: " + e.getClass().getSimpleName());
		}
		if (result == null || result.status() == null) {
			throw new BankCommunicationException("은행 응답 형식 오류");
		}
		try {
			return BankTransferStatus.valueOf(result.status());
		}
		catch (IllegalArgumentException e) {
			throw new BankCommunicationException("알 수 없는 은행 상태: " + result.status());
		}
	}
}
