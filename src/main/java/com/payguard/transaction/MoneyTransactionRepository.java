package com.payguard.transaction;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MoneyTransactionRepository extends JpaRepository<MoneyTransaction, Long> {

	@Query("""
			select t from MoneyTransaction t
			where t.fromAccountId = :accountId or t.toAccountId = :accountId
			order by t.createdAt desc, t.id desc""")
	List<MoneyTransaction> findHistory(long accountId, Pageable pageable);
}
