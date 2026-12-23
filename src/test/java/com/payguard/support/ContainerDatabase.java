package com.payguard.support;

import java.sql.DriverManager;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** JVM 전용 컨테이너. 개발 DB의 주소나 자격 증명을 사용하지 않는다. */
public class ContainerDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final Set<String> DATABASES = ConcurrentHashMap.newKeySet();
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);
    static {
        MYSQL.start();
        REDIS.start();
    }

    public static String newDatabase() {
        String name = "test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(MYSQL.getJdbcUrl().replace("/test", "/mysql"), "root", MYSQL.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
            statement.execute("GRANT ALL ON " + name + ".* TO '" + MYSQL.getUsername() + "'@'%'");
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create isolated test database", e);
        }
        DATABASES.add(name);
        return MYSQL.getJdbcUrl().replace("/test", "/" + name);
    }

    public static boolean owns(java.sql.Connection connection) throws java.sql.SQLException {
        return DATABASES.contains(connection.getCatalog()) && connection.getMetaData().getURL()
                .startsWith("jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/");
    }

    public static String username() { return MYSQL.getUsername(); }
    public static String password() { return MYSQL.getPassword(); }

    public static void resetRedis() throws Exception {
        var result = REDIS.execInContainer("redis-cli", "FLUSHALL");
        if (result.getExitCode() != 0) throw new IllegalStateException("Cannot reset test Redis");
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                "spring.datasource.url=" + newDatabase(),
                "spring.datasource.username=" + username(),
                "spring.datasource.password=" + password(),
                "spring.data.redis.host=" + REDIS.getHost(),
                "spring.data.redis.port=" + REDIS.getMappedPort(6379));
    }
}
