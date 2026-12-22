package com.kharmine.common.testsupport;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 통합 테스트용 MySQL. 운영·Compose와 같은 버전을 쓴다 (TEST 1장, H2 금지).
 * 테스트 JVM마다 컨테이너 하나를 띄워 함께 쓴다.
 */
public final class KharmineMySql {

    /** compose.yaml의 mysql 이미지 태그와 같아야 한다. */
    public static final String IMAGE = "mysql:9.7.4";

    private static final String URL_OPTIONS = "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";

    @SuppressWarnings("resource") // 테스트 JVM이 끝날 때 Testcontainers가 정리한다.
    private static final MySQLContainer CONTAINER = new MySQLContainer(IMAGE)
            .withDatabaseName("kharmine")
            .withCommand(
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    static {
        CONTAINER.start();
    }

    private KharmineMySql() {
    }

    public static String jdbcUrl() {
        return CONTAINER.getJdbcUrl() + URL_OPTIONS;
    }

    public static String username() {
        return CONTAINER.getUsername();
    }

    public static String password() {
        return CONTAINER.getPassword();
    }

    /** 테스트에서는 같은 계정으로 Flyway를 돌린 뒤 앱을 띄운다. */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", KharmineMySql::jdbcUrl);
        registry.add("spring.datasource.username", KharmineMySql::username);
        registry.add("spring.datasource.password", KharmineMySql::password);
        registry.add("spring.flyway.enabled", () -> "true");
        // 시작 검사(ProductionReadinessGuard)는 APP_ENV가 없으면 막는다.
        registry.add("APP_ENV", () -> "test");
    }
}
