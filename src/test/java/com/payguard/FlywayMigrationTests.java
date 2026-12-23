package com.payguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;

import com.payguard.support.ContainerDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class FlywayMigrationTests {
    private Flyway flyway(String url) {
        return Flyway.configure().dataSource(url, ContainerDatabase.username(), ContainerDatabase.password())
                .cleanDisabled(true).load();
    }

    @Test
    void freshDatabaseMigratesAndSecondRunDoesNothing() throws Exception {
        String url = ContainerDatabase.newDatabase();
        var flyway = flyway(url);
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        flyway.validate();
    }

    @Test
    void legacyDatabaseRequiresExplicitBaselineAndPreservesMoneyOnUpgrade() throws Exception {
        String url = ContainerDatabase.newDatabase();
        try (var c = DriverManager.getConnection(url, ContainerDatabase.username(), ContainerDatabase.password())) {
            ScriptUtils.executeSqlScript(c, new ClassPathResource("legacy/schema.sql"));
            try (var s = c.createStatement()) {
                s.executeUpdate("INSERT INTO users(id,email,password_hash,name) VALUES(1,'migration@test.local','!','test')");
                s.executeUpdate("INSERT INTO accounts(id,user_id,account_number,balance) VALUES(1,1,'migration',1000)");
                s.executeUpdate("INSERT INTO transactions(id,to_account_id,amount,type,status) VALUES(1,1,1000,'DEPOSIT','COMPLETED')");
                s.executeUpdate("INSERT INTO ledger_entries(transaction_id,account_id,account_code,entry_type,amount) VALUES(1,NULL,'SYSTEM_FUNDING','DEBIT',1000),(1,1,'USER_ACCOUNT','CREDIT',1000)");
                s.execute("ALTER TABLE ledger_entries DROP CHECK chk_ledger_account_code");
                s.execute("ALTER TABLE ledger_entries ADD CONSTRAINT chk_ledger_account_code CHECK ((account_code='USER_ACCOUNT' AND account_id IS NOT NULL) OR (account_code='SYSTEM_FUNDING' AND account_id IS NULL))");
            }
            var flyway = flyway(url);
            assertThatThrownBy(flyway::migrate).hasMessageContaining("non-empty schema");
            flyway.baseline();
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            flyway.validate();
            try (var s = c.createStatement()) {
                try (var r = s.executeQuery("SELECT a.balance, (SELECT SUM(CASE WHEN entry_type='CREDIT' THEN amount ELSE -amount END) FROM ledger_entries WHERE account_id=a.id) AS ledger_balance FROM accounts a WHERE a.id=1")) {
                    assertThat(r.next()).isTrue();
                    assertThat(r.getLong(1)).isEqualTo(1000).isEqualTo(r.getLong(2));
                }
                try (var r = s.executeQuery("SELECT COUNT(*), SUM(CASE WHEN entry_type='CREDIT' THEN amount ELSE -amount END) FROM ledger_entries WHERE transaction_id=1")) {
                    assertThat(r.next()).isTrue();
                    assertThat(r.getLong(1)).isEqualTo(2);
                    assertThat(r.getLong(2)).isZero();
                }
                try (var r = s.executeQuery("SELECT CHECK_CLAUSE FROM information_schema.CHECK_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE() AND CONSTRAINT_NAME='chk_ledger_account_code'")) {
                    assertThat(r.next()).isTrue();
                    assertThat(r.getString(1)).contains("EXTERNAL_CLEARING");
                }
            }
        }
    }
}
