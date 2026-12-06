package com.payguard.external;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;

import com.payguard.account.Account;
import com.payguard.account.AccountService;
import com.payguard.bank.BankTransferStatus;
import com.payguard.ledger.LedgerEntry;
import com.payguard.ledger.LedgerEntryRepository;
import com.payguard.transaction.MoneyTransaction;
import com.payguard.transaction.MoneyTransactionRepository;
import com.payguard.transaction.TransactionHistoryCache;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 외부 송금의 DB 쪽 처리. 은행 호출은 이 클래스의 트랜잭션 밖({@link OutboxWorker})에서 한다.
 * <ul>
 * <li>요청: 계좌 락 → 금액 예약 → 거래(PENDING_EXTERNAL)·수취 정보·Outbox(PENDING) 저장을 한 트랜잭션으로 처리한다.</li>
 * <li>SUCCESS: 예약분을 출금으로 확정하고 원장 2건(USER_ACCOUNT DEBIT, EXTERNAL_CLEARING CREDIT)을 남긴다.</li>
 * <li>FAILED: 예약만 해제한다. balance와 원장은 그대로다.</li>
 * <li>그 밖(PENDING, NOT_FOUND, 통신 오류): 자동 실패·환불하지 않는다. 재시도 한도까지 재조회하고 넘으면
 * MANUAL_REVIEW로 바꾸며 예약 자금은 유지한다.</li>
 * </ul>
 */
@Service
class ExternalTransferService {

	private final AccountService accounts;
	private final MoneyTransactionRepository transactions;
	private final ExternalTransferRepository externals;
	private final OutboxEventRepository outbox;
	private final LedgerEntryRepository ledger;
	private final EntityManager em;
	private final TransactionHistoryCache historyCache;
	private final int maxAttempts;
	private final long retryDelaySeconds;
	private final long leaseSeconds;

	ExternalTransferService(AccountService accounts, MoneyTransactionRepository transactions,
			ExternalTransferRepository externals, OutboxEventRepository outbox, LedgerEntryRepository ledger,
			EntityManager em, TransactionHistoryCache historyCache, @Value("${payguard.outbox.max-attempts:5}") int maxAttempts,
			@Value("${payguard.outbox.retry-delay-seconds:30}") long retryDelaySeconds,
			@Value("${payguard.outbox.lease-seconds:60}") long leaseSeconds) {
		this.accounts = accounts;
		this.transactions = transactions;
		this.externals = externals;
		this.outbox = outbox;
		this.ledger = ledger;
		this.em = em;
		this.historyCache = historyCache;
		this.maxAttempts = maxAttempts;
		this.retryDelaySeconds = retryDelaySeconds;
		this.leaseSeconds = leaseSeconds;
	}

	record Requested(MoneyTransaction transaction, ExternalTransfer external) {
	}

	/** 은행 호출에 필요한 값. */
	record Attempt(long eventId, int retryCount, String externalReferenceId, String toBankCode,
			String toAccountNumber, long amount) {
	}

	@Transactional
	public Requested request(long userId, long fromAccountId, String toBankCode, String toAccountNumber,
			long amount) {
		Account from = AccountService.requireOwner(accounts.lock(fromAccountId), userId);
		from.reserve(amount);
		MoneyTransaction tx = transactions.save(MoneyTransaction.externalTransfer(fromAccountId, amount));
		String referenceId = "PGX" + UUID.randomUUID().toString().replace("-", "");
		ExternalTransfer external = externals
				.save(new ExternalTransfer(tx.getId(), referenceId, toBankCode, toAccountNumber));
		// TIMESTAMP 컬럼은 소수 초를 반올림하므로 미래 시각으로 저장되지 않게 초 단위로 내린다.
		outbox.save(OutboxEvent.externalTransferRequested(tx.getId(), Instant.now().truncatedTo(ChronoUnit.SECONDS)));
		historyCache.evictAfterCommit(fromAccountId);
		return new Requested(tx, external);
	}

	/**
	 * 처리 대상 이벤트를 SKIP LOCKED로 가져와 PROCESSING으로 표시한다.
	 * READ COMMITTED로 실행해 레코드 락만 잡는다. REPEATABLE READ에서는 범위 스캔이 idx_outbox_due 끝(supremum)에
	 * 갭 락을 남기고, claim UPDATE가 바뀐 (status, next_retry_at) 키를 인덱스 끝에 넣으며 insert intention 락을
	 * 기다리므로, 서로 다른 행을 잡은 작업자끼리 데드락이 났다. 한 행을 한 작업자만 잡는 보장은 행 락과 SKIP LOCKED로 충분하다.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public List<Attempt> claimDue(int limit) {
		Instant now = Instant.now();
		return outbox.findDueForUpdate(now, limit).stream().map(event -> {
			event.claim(now.plusSeconds(leaseSeconds));
			MoneyTransaction tx = transactions.findById(event.getTransactionId()).orElseThrow();
			ExternalTransfer ext = externals.findById(event.getTransactionId()).orElseThrow();
			return new Attempt(event.getId(), event.getRetryCount(), ext.getExternalReferenceId(),
					ext.getToBankCode(), ext.getToAccountNumber(), tx.getAmount());
		}).toList();
	}

	/**
	 * 은행 결과를 반영한다. result가 null이면 통신 오류로 결과를 모르는 경우다.
	 * 계좌 → Outbox 순서로 잠근 뒤 아직 처리 중인지 다시 확인하므로, lease 만료로 같은 이벤트를 두 작업자가 잡아도 한 번만 반영된다.
	 */
	@Transactional
	public void settle(long eventId, BankTransferStatus result) {
		Long transactionId = outbox.findById(eventId).orElseThrow().getTransactionId();
		MoneyTransaction tx = transactions.findById(transactionId).orElseThrow();
		Account account = accounts.lock(tx.getFromAccountId());
		OutboxEvent event = outbox.findByIdForUpdate(eventId).orElseThrow();
		em.refresh(event);
		em.refresh(tx);
		if (event.getStatus() != OutboxEvent.Status.PROCESSING
				|| tx.getStatus() != MoneyTransaction.Status.PENDING_EXTERNAL) {
			return;
		}
		if (result == BankTransferStatus.SUCCESS) {
			account.confirmReserved(tx.getAmount());
			tx.completeExternal();
			ledger.save(LedgerEntry.debit(tx.getId(), account.getId(), tx.getAmount()));
			ledger.save(LedgerEntry.externalClearingCredit(tx.getId(), tx.getAmount()));
			event.complete();
			historyCache.evictAfterCommit(account.getId());
		}
		else if (result == BankTransferStatus.FAILED) {
			account.releaseReserved(tx.getAmount());
			tx.failExternal();
			event.complete();
			historyCache.evictAfterCommit(account.getId());
		}
		else if (!event.scheduleRetry(Instant.now().plusSeconds(retryDelaySeconds), maxAttempts)) {
			tx.markManualReview();
			historyCache.evictAfterCommit(account.getId());
		}
	}
}
