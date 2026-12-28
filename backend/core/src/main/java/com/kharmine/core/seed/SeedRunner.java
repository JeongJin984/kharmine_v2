package com.kharmine.core.seed;

import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/** seed 프로필에서 등록된 {@link DevSeeder}를 순서대로 한 번씩 실행한다. */
public class SeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedRunner.class);

    /** 데모 데이터를 넣어도 되는 환경. 그 밖(값 없음 포함)에서는 시작을 막는다. */
    static final Set<String> ALLOWED_ENVIRONMENTS = Set.of("local", "test");

    private final List<DevSeeder> seeders;

    public SeedRunner(String appEnv, List<DevSeeder> seeders) {
        if (appEnv == null || !ALLOWED_ENVIRONMENTS.contains(appEnv)) {
            throw new IllegalStateException(
                    "Seed data is allowed only when APP_ENV is one of " + ALLOWED_ENVIRONMENTS + ".");
        }
        this.seeders = List.copyOf(seeders);
    }

    @Override
    public void run(ApplicationArguments args) {
        if (seeders.isEmpty()) {
            log.info("No seed data is defined yet. Nothing was inserted.");
            return;
        }
        for (DevSeeder seeder : seeders) {
            log.info("Seeding: {}", seeder.name());
            seeder.seed();
        }
        log.info("Seeding finished. sets={}", seeders.size());
    }
}
