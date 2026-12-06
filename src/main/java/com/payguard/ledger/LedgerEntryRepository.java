package com.payguard.ledger;

import org.springframework.data.repository.Repository;

/** append-only 원장이므로 저장만 노출한다. */
public interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

	LedgerEntry save(LedgerEntry entry);
}
