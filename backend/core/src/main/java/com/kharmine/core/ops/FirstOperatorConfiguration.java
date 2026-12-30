package com.kharmine.core.ops;

import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService.Invited;
import com.kharmine.common.application.identity.PasswordLinks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 최초 관리자 만들기 (admin SPEC A9, ADR 0036·0039). 운영자 계정은 서비스 회원 계정과 표가 다르다. 첫 운영자는
 * 배포 스크립트가 core 이미지를 이 프로필로 한 번 실행해 만든다. 링크는 관리자 페이지의 비밀번호 설정 화면으로 간다. 권한을 관리할 수 있는 활성 관리자가 이미 있으면 거부한다.
 * 비밀번호는 받지 않는다. 일회용 비밀번호 설정 링크를 표준 출력에 한 번 찍고 끝낸다(로그 수집기로 가는 로거를 쓰지 않는다).
 */
@Configuration(proxyBeanMethods = false)
@Profile(FirstOperatorConfiguration.PROFILE)
public class FirstOperatorConfiguration {

    public static final String PROFILE = "first-operator";
    /** 배포 스크립트가 이 표시 뒤의 주소만 골라 보여 준다. */
    public static final String LINK_MARKER = "PASSWORD_LINK ";

    private static final Logger log = LoggerFactory.getLogger(FirstOperatorConfiguration.class);

    @Bean
    ApplicationRunner firstOperatorRunner(
            OperatorProvisioningService provisioning,
            @Value("${APP_PUBLIC_ORIGIN:}") String publicOrigin,
            @Value("${FIRST_OPERATOR_EMAIL:}") String email,
            @Value("${FIRST_OPERATOR_NICKNAME:}") String nickname) {
        return args -> {
            if (email.isBlank() || nickname.isBlank() || publicOrigin.isBlank()) {
                throw new IllegalStateException(
                        "FIRST_OPERATOR_EMAIL, FIRST_OPERATOR_NICKNAME and APP_PUBLIC_ORIGIN are required.");
            }
            Invited invited = provisioning.inviteFirstOperator(email, nickname);
            // 이메일·토큰은 로그에 남기지 않는다.
            log.info(invited.created()
                    ? "Created the first administrator account. operatorId={}"
                    : "The account already existed. Issued a new password link. operatorId={}", invited.operatorId());
            System.out.println(LINK_MARKER + PasswordLinks.ofOperator(publicOrigin, invited.token()));
        };
    }

}
