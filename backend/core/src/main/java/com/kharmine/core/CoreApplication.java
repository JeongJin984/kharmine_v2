package com.kharmine.core;

import com.kharmine.core.ops.FirstOperatorConfiguration;
import com.kharmine.core.seed.BootstrapAdminConfiguration;
import com.kharmine.core.seed.SeedConfiguration;
import java.util.Arrays;
import java.util.List;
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
        List<String> profiles = Arrays.asList(context.getEnvironment().getActiveProfiles());
        // 한 번 실행하고 끝나는 작업 프로필 (Flyway 적용, 로컬 데모 데이터, 로컬 최초 관리자, 배포 환경의 최초 관리자).
        if (profiles.contains(MIGRATE_PROFILE)
                || profiles.contains(SeedConfiguration.PROFILE)
                || profiles.contains(BootstrapAdminConfiguration.PROFILE)
                || profiles.contains(FirstOperatorConfiguration.PROFILE)) {
            System.exit(SpringApplication.exit(context));
        }
    }
}
