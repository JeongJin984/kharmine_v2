package com.kharmine.core;

import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

/** api 프로세스. 사용자 REST API {@code /api/v1/**}. admin·worker 없이 동작한다. */
@SpringBootApplication(scanBasePackages = {"com.kharmine.common", "com.kharmine.core"})
public class CoreApplication {

    /** Flyway만 적용하고 끝내는 프로필 (ARCH 3장). */
    static final String MIGRATE_PROFILE = "migrate";

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(CoreApplication.class, args);
        if (Arrays.asList(context.getEnvironment().getActiveProfiles()).contains(MIGRATE_PROFILE)) {
            System.exit(SpringApplication.exit(context));
        }
    }
}
