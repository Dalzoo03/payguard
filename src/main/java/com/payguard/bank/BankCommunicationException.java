package com.payguard.bank;

/** 은행 응답을 받지 못했다. 은행에서 송금이 실행됐는지는 알 수 없다. */
public class BankCommunicationException extends RuntimeException {

	public BankCommunicationException(String message) {
		super(message);
	}
}
