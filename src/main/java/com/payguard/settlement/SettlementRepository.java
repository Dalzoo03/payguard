package com.payguard.settlement;

import java.time.LocalDate;
import java.util.Optional;

import org.springframework.data.repository.Repository;

public interface SettlementRepository extends Repository<Settlement, Long> {

	Optional<Settlement> findBySettlementDate(LocalDate settlementDate);
}
