package com.payguard.settlement;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.persistence.EntityManager;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 일일 정산. 기준일의 COMPLETED 거래 건수·금액 합계를 settlements에 저장한다.
 * settlement_date UNIQUE 위에서 upsert하므로 같은 날짜로 다시 실행해도 행은 1건이고 값은 최신 집계로 바뀐다.
 */
@Service
public class SettlementService {

	private final EntityManager em;
	private final SettlementRepository settlements;

	SettlementService(EntityManager em, SettlementRepository settlements) {
		this.em = em;
		this.settlements = settlements;
	}

	@Transactional
	public Settlement run(LocalDate date) {
		BusinessDay day = BusinessDay.of(date);
		Object[] row = (Object[]) em.createNativeQuery("""
				SELECT COUNT(*), COALESCE(SUM(amount), 0) FROM transactions
				WHERE status = 'COMPLETED' AND created_at >= :from AND created_at < :to""")
				.setParameter("from", day.from()).setParameter("to", day.to()).getSingleResult();
		long count = ((Number) row[0]).longValue();
		// SUM(BIGINT)은 DECIMAL이다. long 범위를 넘으면 잘라 저장하지 않고 실패시킨다.
		long amount = new BigDecimal(row[1].toString()).longValueExact();
		em.createNativeQuery("""
				INSERT INTO settlements (settlement_date, total_count, total_amount, status)
				VALUES (:date, :count, :amount, 'COMPLETED') AS n
				ON DUPLICATE KEY UPDATE total_count = n.total_count, total_amount = n.total_amount,
					status = n.status""")
				.setParameter("date", date).setParameter("count", count).setParameter("amount", amount)
				.executeUpdate();
		em.clear();
		return settlements.findBySettlementDate(date).orElseThrow();
	}
}
