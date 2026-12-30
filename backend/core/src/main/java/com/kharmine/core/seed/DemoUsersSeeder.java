package com.kharmine.core.seed;

import com.kharmine.common.application.identity.AccountProvisioningService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 데모 사용자 A·B (TEST 3장 fixture의 사용자). 이미 있으면 건드리지 않는다.
 *
 * <p>비밀번호는 코드에 없다. {@code scripts/dev/dev-init.sh}가 {@code .env}에 무작위로 만든
 * {@code DEV_SEED_USER_PASSWORD}를 쓴다. 값이 없으면 사용자를 만들지 않는다(고정 기본 비밀번호 금지).
 */
@Component
@Profile(SeedConfiguration.PROFILE)
@Order(10)
class DemoUsersSeeder implements DevSeeder {

    static final String USER_A_EMAIL = "demo-a@example.com";
    static final String USER_B_EMAIL = "demo-b@example.com";

    private static final Logger log = LoggerFactory.getLogger(DemoUsersSeeder.class);

    private final AccountProvisioningService provisioning;
    private final String password;

    DemoUsersSeeder(
            AccountProvisioningService provisioning, @Value("${DEV_SEED_USER_PASSWORD:}") String password) {
        this.provisioning = provisioning;
        this.password = password;
    }

    @Override
    public String name() {
        return "demo users A and B";
    }

    @Override
    public void seed() {
        if (password == null || password.isBlank()) {
            log.warn("DEV_SEED_USER_PASSWORD is not set. Demo users were not created.");
            return;
        }
        boolean createdA = provisioning.ensureActiveUser(USER_A_EMAIL, "데모A", password, false).created();
        boolean createdB = provisioning.ensureActiveUser(USER_B_EMAIL, "데모B", password, false).created();
        log.info("Demo users ready. createdA={} createdB={}", createdA, createdB);
    }
}
