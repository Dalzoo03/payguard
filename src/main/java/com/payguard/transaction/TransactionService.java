package com.payguard.transaction;

import java.util.List;

import com.payguard.account.Account;
import com.payguard.account.AccountService;
import com.payguard.ledger.LedgerEntry;
import com.payguard.ledger.LedgerEntryRepository;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 잔액 변경, 거래 기록, 원장 2건을 하나의 DB 트랜잭션으로 처리한다.
 * 잔액을 바꾸기 전에 계좌 행에 비관적 쓰기 락(SELECT ... FOR UPDATE)을 건다.
 * 송금은 데드락을 피하려고 항상 계좌 ID 오름차순으로 락을 획득한다.
 */
@Service
class TransactionService {

	private final AccountService accounts;
	private final MoneyTransactionRepository transactions;
	private final LedgerEntryRepository ledger;
	private final TransactionHistoryCache historyCache;

	TransactionService(AccountService accounts, MoneyTransactionRepository transactions,
			LedgerEntryRepository ledger, TransactionHistoryCache historyCache) {
		this.accounts = accounts;
		this.transactions = transactions;
		this.ledger = ledger;
		this.historyCache = historyCache;
	}

	@Transactional
	public MoneyTransaction deposit(long userId, long accountId, long amount) {
		Account account = AccountService.requireOwner(accounts.lock(accountId), userId);
		account.deposit(amount);
		MoneyTransaction tx = transactions.save(MoneyTransaction.deposit(accountId, amount));
		ledger.save(LedgerEntry.systemFundingDebit(tx.getId(), amount));
		ledger.save(LedgerEntry.credit(tx.getId(), accountId, amount));
		historyCache.evictAfterCommit(accountId);
		return tx;
	}

	@Transactional
	public MoneyTransaction transfer(long userId, long fromAccountId, long toAccountId, long amount) {
		if (fromAccountId == toAccountId) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 계좌로는 송금할 수 없습니다.");
		}
		Account first = accounts.lock(Math.min(fromAccountId, toAccountId));
		Account second = accounts.lock(Math.max(fromAccountId, toAccountId));
		Account from = first.getId() == fromAccountId ? first : second;
		Account to = from == first ? second : first;
		AccountService.requireOwner(from, userId);
		from.withdraw(amount);
		to.deposit(amount);
		MoneyTransaction tx = transactions.save(MoneyTransaction.transfer(fromAccountId, toAccountId, amount));
		ledger.save(LedgerEntry.debit(tx.getId(), fromAccountId, amount));
		ledger.save(LedgerEntry.credit(tx.getId(), toAccountId, amount));
		historyCache.evictAfterCommit(fromAccountId, toAccountId);
		return tx;
	}

	@Transactional(readOnly = true)
	public List<TransactionResponse> history(long userId, long accountId, int page, int size) {
		// 소유권 검증을 캐시 조회보다 먼저 한다.
		accounts.findOwned(accountId, userId);
		return historyCache.get(accountId, page, size, () -> transactions.findHistory(accountId, PageRequest.of(page, size))
				.stream().map(TransactionResponse::from).toList());
	}
}
