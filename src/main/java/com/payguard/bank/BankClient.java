package com.payguard.bank;

/**
 * 외부 은행 송금 계약.
 * <ul>
 * <li>{@link #sendTransfer}는 externalReferenceId 기준으로 멱등이다. 같은 ID로 다시 보내도 송금은 한 번만 실행되고
 * 처음 결과를 돌려준다.</li>
 * <li>응답을 받지 못하면(타임아웃·통신 오류) {@link BankCommunicationException}을 던진다. 이때 은행 쪽 실행 여부는
 * 알 수 없으므로 호출자는 실패로 확정하면 안 된다.</li>
 * </ul>
 */
public interface BankClient {

	BankTransferStatus sendTransfer(String externalReferenceId, String toBankCode, String toAccountNumber,
			long amount);

	BankTransferStatus getTransferStatus(String externalReferenceId);
}
