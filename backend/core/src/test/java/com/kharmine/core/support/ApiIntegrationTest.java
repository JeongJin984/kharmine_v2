package com.kharmine.core.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.testsupport.KharmineMySql;
import com.kharmine.core.support.TestSupportConfiguration.MutableClock;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 실제 MySQL·실제 HTTP·실제 세션 저장소로 도는 API 테스트의 공통 틀.
 * 테스트끼리 데이터가 섞이지 않도록 사용자마다 고유한 이메일·닉네임을 쓴다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // 테스트 클라이언트가 http로 쿠키를 주고받는다.
        properties = "SESSION_COOKIE_SECURE=false")
@Import(TestSupportConfiguration.class)
public abstract class ApiIntegrationTest {

    public static final String PASSWORD = "correct horse battery staple";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected AccountProvisioningService provisioning;

    @Autowired
    protected com.kharmine.common.application.operator.OperatorProvisioningService operatorProvisioning;

    @Autowired
    protected UserAccountStore userAccounts;

    @Autowired
    protected MutableClock clock;

    @Autowired
    protected LoginRateLimiter loginRateLimiter;

    @BeforeEach
    void resetSharedState() {
        clock.resetToNow();
        loginRateLimiter.reset();
    }

    protected ApiClient browser() {
        return new ApiClient(port);
    }

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    protected static String uniqueNickname() {
        return "n" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
    }

    /**
     * 운영자가 계정을 만든 것과 같다(ADR 0036). 돌려주는 값은 비밀번호 설정 링크에 들어가는 일회용 토큰이다.
     * 권한·사유·감사를 거치는 어드민 화면은 admin 모듈의 테스트가 본다.
     */
    protected String invite(String email, String nickname) {
        return provisioning.createPendingUser(email, nickname).token();
    }

    /** 운영자가 그 계정의 비밀번호 설정 링크를 새로 낸 것과 같다. */
    protected String passwordLink(String email) {
        UUID userId = userAccounts.findByEmailNormalized(email.toLowerCase(Locale.ROOT))
                .orElseThrow()
                .id();
        return provisioning.issuePasswordLink(userId);
    }

    /** 운영자가 만들고 링크로 비밀번호({@link #PASSWORD})까지 정한 활성 계정의 이메일. */
    protected String verifiedUser() {
        String email = uniqueEmail();
        String token = invite(email, uniqueNickname());
        assertThat(browser().post("/password-resets", Map.of("token", token, "newPassword", PASSWORD)).status())
                .isEqualTo(201);
        return email;
    }

    /** 새 브라우저로 로그인한다. */
    protected ApiClient loggedIn(String email) {
        ApiClient client = browser();
        assertThat(client.post("/sessions", Map.of("email", email, "password", PASSWORD)).status())
                .isEqualTo(201);
        return client;
    }
}
