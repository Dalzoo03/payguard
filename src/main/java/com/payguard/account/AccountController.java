package com.payguard.account;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/accounts")
class AccountController {

	private final AccountService accounts;

	AccountController(AccountService accounts) {
		this.accounts = accounts;
	}

	record AccountResponse(Long id, String accountNumber, long balance, long reservedAmount, long availableBalance) {

		static AccountResponse from(Account a) {
			return new AccountResponse(a.getId(), a.getAccountNumber(), a.getBalance(), a.getReservedAmount(),
					a.getAvailableBalance());
		}
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	AccountResponse open(@RequestHeader("X-User-Id") long userId) {
		return AccountResponse.from(accounts.open(userId));
	}

	@GetMapping("/{accountId}")
	AccountResponse get(@RequestHeader("X-User-Id") long userId, @PathVariable long accountId) {
		return AccountResponse.from(accounts.findOwned(accountId, userId));
	}
}
