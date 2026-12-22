package com.kharmine.core.seed;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.AccountProvisioningService.Provisioned;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 로컬 관리자 계정을 {@code .env} 값으로 만든다 (ADR 0009). 대화형 {@code bootstrap-dev-user.sh}의 대안이다.
 *
 * <p>{@code BOOTSTRAP_ADMIN_EMAIL}·{@code _NICKNAME}·{@code _PASSWORD}가 모두 비어 있으면 아무것도 하지 않는다.
 * 일부만 있으면 조용히 넘어가지 않고 실패한다. 같은 이메일의 계정이 이미 있으면 관리자 그룹에 넣기만 하고
 * 비밀번호·닉네임은 바꾸지 않는다. seed 프로필(로컬·테스트 전용)에서만 돈다. 비밀번호는 코드에 없다.
 */
@Component
@Profile(SeedConfiguration.PROFILE)
@Order(20)
class LocalAdminSeeder implements DevSeeder {

    private static final Logger log = LoggerFactory.getLogger(LocalAdminSeeder.class);

    private final AccountProvisioningService provisioning;
    private final String email;
    private final String nickname;
    private final String password;

    LocalAdminSeeder(
            AccountProvisioningService provisioning,
            @Value("${BOOTSTRAP_ADMIN_EMAIL:}") String email,
            @Value("${BOOTSTRAP_ADMIN_NICKNAME:}") String nickname,
            @Value("${BOOTSTRAP_ADMIN_PASSWORD:}") String password) {
        this.provisioning = provisioning;
        this.email = email;
        this.nickname = nickname;
        this.password = password;
    }

    @Override
    public String name() {
        return "local administrator";
    }

    @Override
    public void seed() {
        boolean none = email.isBlank() && nickname.isBlank() && password.isBlank();
        if (none) {
            log.info("BOOTSTRAP_ADMIN_* is not set. No administrator was created.");
            return;
        }
        if (email.isBlank() || nickname.isBlank() || password.isBlank()) {
            throw new IllegalStateException(
                    "Set all of BOOTSTRAP_ADMIN_EMAIL, BOOTSTRAP_ADMIN_NICKNAME and BOOTSTRAP_ADMIN_PASSWORD,"
                            + " or leave all three empty.");
        }
        Provisioned result = provisioning.ensureActiveUser(email, nickname, password, true);
        // 이메일·비밀번호는 남기지 않는다.
        log.info(
                result.created()
                        ? "Local administrator created. userId={}"
                        : "Local administrator already existed; password and nickname were left unchanged. userId={}",
                result.userId());
    }
}
