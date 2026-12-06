package com.payguard.external;

import org.springframework.data.jpa.repository.JpaRepository;

interface ExternalTransferRepository extends JpaRepository<ExternalTransfer, Long> {
}
