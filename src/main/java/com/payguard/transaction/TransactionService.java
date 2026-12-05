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
 * 동시 요청에 대한 제어는 아직 없다(로드맵 2단계).
 */
@Service
class TransactionService {

	private final AccountService accounts;
	private final MoneyTransactionRepository transactions;
	private final LedgerEntryRepository ledger;

	TransactionService(AccountService accounts, MoneyTransactionRepository transactions,
			LedgerEntryRepository ledger) {
		this.accounts = accounts;
		this.transactions = transactions;
		this.ledger = ledger;
	}

	@Transactional
	public MoneyTransaction deposit(long userId, long accountId, long amount) {
		Account account = accounts.findOwned(accountId, userId);
		account.deposit(amount);
		MoneyTransaction tx = transactions.save(MoneyTransaction.deposit(accountId, amount));
		ledger.save(LedgerEntry.systemFundingDebit(tx.getId(), amount));
		ledger.save(LedgerEntry.credit(tx.getId(), accountId, amount));
		return tx;
	}

	@Transactional
	public MoneyTransaction transfer(long userId, long fromAccountId, long toAccountId, long amount) {
		if (fromAccountId == toAccountId) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "같은 계좌로는 송금할 수 없습니다.");
		}
		Account from = accounts.findOwned(fromAccountId, userId);
		Account to = accounts.find(toAccountId);
		from.withdraw(amount);
		to.deposit(amount);
		MoneyTransaction tx = transactions.save(MoneyTransaction.transfer(fromAccountId, toAccountId, amount));
		ledger.save(LedgerEntry.debit(tx.getId(), fromAccountId, amount));
		ledger.save(LedgerEntry.credit(tx.getId(), toAccountId, amount));
		return tx;
	}

	@Transactional(readOnly = true)
	public List<MoneyTransaction> history(long userId, long accountId, int page, int size) {
		accounts.findOwned(accountId, userId);
		return transactions.findHistory(accountId, PageRequest.of(page, size));
	}
}
