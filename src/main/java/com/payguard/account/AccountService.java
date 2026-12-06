package com.payguard.account;

import java.util.UUID;

import com.payguard.user.UserRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AccountService {

	private final AccountRepository accounts;
	private final UserRepository users;

	AccountService(AccountRepository accounts, UserRepository users) {
		this.accounts = accounts;
		this.users = users;
	}

	@Transactional
	public Account open(long userId) {
		if (!users.existsById(userId)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다.");
		}
		String accountNumber = UUID.randomUUID().toString().replace("-", "").substring(0, 30);
		return accounts.save(new Account(userId, accountNumber));
	}

	public Account find(long accountId) {
		return accounts.findById(accountId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "계좌를 찾을 수 없습니다."));
	}

	public Account findOwned(long accountId, long userId) {
		return requireOwner(find(accountId), userId);
	}

	/** 호출자의 트랜잭션 안에서 계좌 행에 비관적 쓰기 락을 건다. */
	public Account lock(long accountId) {
		return accounts.findByIdForUpdate(accountId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "계좌를 찾을 수 없습니다."));
	}

	public static Account requireOwner(Account account, long userId) {
		if (account.getUserId() != userId) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, "계좌에 접근할 권한이 없습니다.");
		}
		return account;
	}
}
