package com.payguard.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Entity
@Table(name = "accounts")
public class Account {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", updatable = false)
	private Long userId;

	@Column(name = "account_number", updatable = false)
	private String accountNumber;

	private long balance;

	@Column(name = "reserved_amount")
	private long reservedAmount;

	protected Account() {
	}

	public Account(Long userId, String accountNumber) {
		this.userId = userId;
		this.accountNumber = accountNumber;
	}

	public void deposit(long amount) {
		requirePositive(amount);
		if (amount > Long.MAX_VALUE - balance) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "잔액 한도를 초과합니다.");
		}
		balance += amount;
	}

	public void withdraw(long amount) {
		requirePositive(amount);
		if (amount > getAvailableBalance()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "잔액이 부족합니다.");
		}
		balance -= amount;
	}

	private static void requirePositive(long amount) {
		if (amount <= 0) {
			throw new IllegalArgumentException("amount must be positive");
		}
	}

	public Long getId() {
		return id;
	}

	public Long getUserId() {
		return userId;
	}

	public String getAccountNumber() {
		return accountNumber;
	}

	public long getBalance() {
		return balance;
	}

	public long getReservedAmount() {
		return reservedAmount;
	}

	public long getAvailableBalance() {
		return balance - reservedAmount;
	}
}
