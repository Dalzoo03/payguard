package com.payguard.external;

import java.util.List;

import com.payguard.bank.BankClient;
import com.payguard.bank.BankCommunicationException;
import com.payguard.bank.BankTransferStatus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Outbox 이벤트를 꺼내 모의 은행을 호출하고 결과를 반영한다. 은행 호출은 DB 트랜잭션 밖에서 한다.
 * 첫 시도는 송금을 요청하고, 재시도는 먼저 결과를 조회한다(같은 참조 ID로 다시 송금하지 않는다).
 */
@Component
public class OutboxWorker {

	private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);
	private static final int BATCH_SIZE = 50;

	private final ExternalTransferService service;
	private final BankClient bank;

	OutboxWorker(ExternalTransferService service, BankClient bank) {
		this.service = service;
		this.bank = bank;
	}

	/** @return 이번에 가져간 이벤트 수 */
	public int processDue() {
		List<ExternalTransferService.Attempt> attempts = service.claimDue(BATCH_SIZE);
		for (ExternalTransferService.Attempt attempt : attempts) {
			try {
				service.settle(attempt.eventId(), callBank(attempt));
			}
			catch (RuntimeException e) {
				// 반영에 실패하면 이벤트는 PROCESSING으로 남고 lease가 지난 뒤 다시 처리된다.
				log.error("outbox event {} settle failed", attempt.eventId(), e);
			}
		}
		return attempts.size();
	}

	private BankTransferStatus callBank(ExternalTransferService.Attempt a) {
		try {
			if (a.retryCount() == 0) {
				return bank.sendTransfer(a.externalReferenceId(), a.toBankCode(), a.toAccountNumber(), a.amount());
			}
			return bank.getTransferStatus(a.externalReferenceId());
		}
		catch (BankCommunicationException e) {
			log.warn("outbox event {} bank call unconfirmed: {}", a.eventId(), e.getMessage());
			return null;
		}
	}
}
