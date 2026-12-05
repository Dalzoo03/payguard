CREATE TABLE IF NOT EXISTS users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    email VARCHAR(100) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    name VARCHAR(50) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS accounts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    account_number VARCHAR(30) NOT NULL UNIQUE,
    balance BIGINT NOT NULL DEFAULT 0,
    reserved_amount BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_accounts_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT chk_accounts_balance_non_negative CHECK (balance >= 0),
    CONSTRAINT chk_accounts_reserved_non_negative CHECK (reserved_amount >= 0),
    CONSTRAINT chk_accounts_balance_covers_reserved CHECK (balance >= reserved_amount)
);

CREATE TABLE IF NOT EXISTS transactions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    from_account_id BIGINT NULL,
    to_account_id BIGINT NULL,
    amount BIGINT NOT NULL,
    type VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_tx_from_created (from_account_id, created_at DESC),
    INDEX idx_tx_to_created (to_account_id, created_at DESC),
    CONSTRAINT fk_tx_from_account FOREIGN KEY (from_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_tx_to_account FOREIGN KEY (to_account_id) REFERENCES accounts (id),
    CONSTRAINT chk_tx_amount_positive CHECK (amount > 0)
);

-- 불변(append-only) 원장: 수정·삭제하지 않는다.
CREATE TABLE IF NOT EXISTS ledger_entries (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id BIGINT NOT NULL,
    account_id BIGINT NULL,
    account_code VARCHAR(20) NOT NULL,
    entry_type VARCHAR(10) NOT NULL,
    amount BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_ledger_account (account_id),
    CONSTRAINT fk_ledger_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_ledger_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT chk_ledger_account_code CHECK (
        (account_code = 'USER_ACCOUNT' AND account_id IS NOT NULL)
        OR (account_code IN ('SYSTEM_FUNDING', 'EXTERNAL_CLEARING') AND account_id IS NULL)
    ),
    CONSTRAINT chk_ledger_entry_type CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_ledger_amount_positive CHECK (amount > 0)
);

-- 기존 볼륨(2단계 이전에 만든 DB)은 CREATE TABLE IF NOT EXISTS로 바뀌지 않으므로,
-- 원장 계정 코드 CHECK에 EXTERNAL_CLEARING이 없을 때만 다시 만든다. 기존 행은 모두 새 조건을 만족한다.
SET @ledger_check_outdated = (
    SELECT COUNT(*) FROM information_schema.CHECK_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE()
      AND CONSTRAINT_NAME = 'chk_ledger_account_code'
      AND CHECK_CLAUSE NOT LIKE '%EXTERNAL_CLEARING%'
);
SET @sql = IF(@ledger_check_outdated > 0,
    'ALTER TABLE ledger_entries DROP CHECK chk_ledger_account_code', 'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @sql = IF(@ledger_check_outdated > 0,
    'ALTER TABLE ledger_entries ADD CONSTRAINT chk_ledger_account_code CHECK ((account_code = ''USER_ACCOUNT'' AND account_id IS NOT NULL) OR (account_code IN (''SYSTEM_FUNDING'', ''EXTERNAL_CLEARING'') AND account_id IS NULL))',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 외부 송금 1건(transactions.type = EXTERNAL_TRANSFER)의 수취 정보. transactions와 1:1이다.
CREATE TABLE IF NOT EXISTS external_transfers (
    transaction_id BIGINT PRIMARY KEY,
    external_reference_id VARCHAR(64) NOT NULL UNIQUE,
    to_bank_code VARCHAR(10) NOT NULL,
    to_account_number VARCHAR(30) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_ext_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (id)
);

CREATE TABLE IF NOT EXISTS outbox_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_type VARCHAR(30) NOT NULL,
    transaction_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_outbox_event_tx (event_type, transaction_id),
    INDEX idx_outbox_due (status, next_retry_at),
    CONSTRAINT fk_outbox_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'MANUAL_REVIEW')),
    CONSTRAINT chk_outbox_retry_non_negative CHECK (retry_count >= 0)
);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    idempotency_key VARCHAR(100) NOT NULL UNIQUE,
    user_id BIGINT NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    response_status INT NOT NULL,
    response_body TEXT NULL,
    expires_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_idem_expires (expires_at)
);

CREATE TABLE IF NOT EXISTS settlements (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    settlement_date DATE NOT NULL UNIQUE,
    total_count BIGINT NOT NULL DEFAULT 0,
    total_amount BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'READY',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 4단계 대사 결과. 일자별 리포트 1건이며 재실행하면 같은 행의 결과를 새로 계산한 값으로 바꾼다.
-- 대사는 불일치를 기록만 하고 계좌 잔액·원장을 보정하지 않는다.
CREATE TABLE IF NOT EXISTS reconciliation_reports (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    report_date DATE NOT NULL UNIQUE,
    mismatch_count BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT chk_recon_report_status CHECK (status IN ('RUNNING', 'COMPLETED'))
);

CREATE TABLE IF NOT EXISTS reconciliation_mismatches (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    report_id BIGINT NOT NULL,
    mismatch_type VARCHAR(30) NOT NULL,
    transaction_id BIGINT NULL,
    account_id BIGINT NULL,
    external_reference_id VARCHAR(64) NULL,
    expected_value VARCHAR(40) NULL,
    actual_value VARCHAR(40) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_recon_mismatch_report (report_id),
    CONSTRAINT fk_recon_mismatch_report FOREIGN KEY (report_id) REFERENCES reconciliation_reports (id),
    CONSTRAINT chk_recon_mismatch_type CHECK (
        mismatch_type IN ('LEDGER_IMBALANCE', 'BALANCE_MISMATCH', 'EXTERNAL_MISMATCH'))
);
