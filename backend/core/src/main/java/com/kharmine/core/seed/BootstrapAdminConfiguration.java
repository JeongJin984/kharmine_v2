package com.kharmine.core.seed;

import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService.Provisioned;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 로컬 최초 관리자(운영자 계정, ADR 0039) 만들기 (admin SPEC A9). 비밀번호를 받아 바로 활성 계정을 만드는 로컬 전용 경로다. {@code scripts/dev/bootstrap-dev-user.sh}가 대화형으로 받은 값을
 * 환경변수로 넘겨 core 이미지를 이 프로필로 한 번 실행한다. 로컬·테스트에서만 동작하고, 고정 계정을 만들지 않는다.
 * 배포 환경의 최초 관리자는 {@code FirstOperatorConfiguration}이 일회용 링크로 만든다.
 */
@Configuration(proxyBeanMethods = false)
@Profile(BootstrapAdminConfiguration.PROFILE)
public class BootstrapAdminConfiguration {

    public static final String PROFILE = "bootstrap-admin";

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminConfiguration.class);

    @Bean
    ApplicationRunner bootstrapAdminRunner(
            OperatorProvisioningService provisioning,
            @Value("${APP_ENV:}") String appEnv,
            @Value("${BOOTSTRAP_ADMIN_EMAIL:}") String email,
            @Value("${BOOTSTRAP_ADMIN_NICKNAME:}") String nickname,
            @Value("${BOOTSTRAP_ADMIN_PASSWORD:}") String password) {
        if (!SeedRunner.ALLOWED_ENVIRONMENTS.contains(appEnv)) {
            throw new IllegalStateException(
                    "Admin bootstrap is allowed only when APP_ENV is one of " + SeedRunner.ALLOWED_ENVIRONMENTS + ".");
        }
        return args -> {
            if (email.isBlank() || nickname.isBlank() || password.isBlank()) {
                throw new IllegalStateException(
                        "BOOTSTRAP_ADMIN_EMAIL, BOOTSTRAP_ADMIN_NICKNAME and BOOTSTRAP_ADMIN_PASSWORD are required.");
            }
            Provisioned result = provisioning.ensureActiveOperator(email, nickname, password);
            // 이메일·비밀번호는 남기지 않는다.
            log.info(
                    result.created()
                            ? "Created a new administrator account. operatorId={}"
                            : "An operator with this email already existed and now belongs to the operators group."
                                    + " Its password was not changed. operatorId={}",
                    result.operatorId());
        };
    }
}
