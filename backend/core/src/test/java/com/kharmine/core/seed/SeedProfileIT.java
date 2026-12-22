package com.kharmine.core.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.testsupport.KharmineMySql;
import com.kharmine.core.CoreApplication;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Compose의 seed 작업과 같은 방식: core 앱을 seed 프로필로 띄우면 웹 없이 등록된 데모 데이터만 넣는다. */
class SeedProfileIT {

    private static final AtomicInteger RUNS = new AtomicInteger();

    @Configuration(proxyBeanMethods = false)
    static class CountingSeederConfiguration {

        @Bean
        DevSeeder countingSeeder() {
            return new DevSeeder() {
                @Override
                public String name() {
                    return "counting";
                }

                @Override
                public void seed() {
                    RUNS.incrementAndGet();
                }
            };
        }
    }

    @BeforeEach
    void reset() {
        RUNS.set(0);
    }

    private static SpringApplicationBuilder seedApp(String appEnv) {
        return new SpringApplicationBuilder(CoreApplication.class, CountingSeederConfiguration.class)
                .profiles(SeedConfiguration.PROFILE)
                .properties(
                        "APP_ENV=" + appEnv,
                        "DB_URL=" + KharmineMySql.jdbcUrl(),
                        "DB_USERNAME=" + KharmineMySql.username(),
                        "DB_PASSWORD=" + KharmineMySql.password(),
                        // 테스트 DB에는 스키마가 아직 없을 수 있어 여기서만 Flyway를 켠다.
                        "spring.flyway.enabled=true");
    }

    @Test
    void seedProfileRunsSeedersOnceWithoutWeb() {
        try (ConfigurableApplicationContext context = seedApp("local").run()) {
            assertThat(RUNS.get()).isEqualTo(1);
            assertThat(context.getBeansOfType(SeedRunner.class)).hasSize(1);
        }
    }

    @Test
    void seedProfileRefusesToStartOutsideLocalOrTest() {
        assertThatThrownBy(() -> seedApp("prod").run()).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(RUNS.get()).isZero();
    }
}
