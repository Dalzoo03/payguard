package com.payguard.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/** 캐시된 Spring 컨텍스트에서도 각 테스트 메서드는 빈 데이터로 시작한다. */
public class CleanDatabaseListener extends AbstractTestExecutionListener {
    @Override
    public int getOrder() { return 3000; }

    @Override
    public void beforeTestMethod(TestContext context) {
        var jdbc = context.getApplicationContext().getBean(JdbcTemplate.class);
        try (var connection = jdbc.getDataSource().getConnection(); var statement = connection.createStatement()) {
            // 개발 DB를 잘못 지정한 경우 삭제하지 않는다.
            if (!ContainerDatabase.owns(connection)) {
                throw new IllegalStateException("Refusing to clean a non-test database");
            }
            var tables = jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'", String.class);
            ContainerDatabase.resetRedis();
            statement.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                for (String table : tables) statement.execute("TRUNCATE TABLE `" + table + "`");
            } finally {
                statement.execute("SET FOREIGN_KEY_CHECKS=1");
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot reset test database", e);
        }
    }
}
