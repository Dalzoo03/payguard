-- 기존 볼륨(2단계 이전에 만든 DB)은 CREATE TABLE IF NOT EXISTS로 바뀌지 않으므로,
-- 원장 계정 코드 CHECK에 EXTERNAL_CLEARING이 없을 때만 다시 만든다. 기존 행은 모두 새 조건을 만족한다.
SET @ledger_check_outdated = (
    SELECT COUNT(*) FROM information_schema.CHECK_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA = DATABASE()
      AND CONSTRAINT_NAME = 'chk_ledger_account_code'
      AND CHECK_CLAUSE NOT LIKE '%EXTERNAL_CLEARING%'
);
SET @sql = IF(@ledger_check_outdated > 0,
    'ALTER TABLE ledger_entries DROP CHECK chk_ledger_account_code, ADD CONSTRAINT chk_ledger_account_code CHECK ((account_code = ''USER_ACCOUNT'' AND account_id IS NOT NULL) OR (account_code IN (''SYSTEM_FUNDING'', ''EXTERNAL_CLEARING'') AND account_id IS NULL))',
    'DO 0');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
