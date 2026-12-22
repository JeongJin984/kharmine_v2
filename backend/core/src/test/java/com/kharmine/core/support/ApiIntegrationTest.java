package com.kharmine.core.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.testsupport.KharmineMySql;
import com.kharmine.core.support.TestSupportConfiguration.MutableClock;
import com.kharmine.core.support.TestSupportConfiguration.TestMailbox;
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
    protected TestMailbox mailbox;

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

    protected static Map<String, String> signUpBody(String email, String nickname) {
        return Map.of("email", email, "password", PASSWORD, "nickname", nickname);
    }

    /** 가입 → 이메일 확인까지 마친 계정의 이메일. */
    protected String verifiedUser() {
        String email = uniqueEmail();
        ApiClient anonymous = browser();
        assertThat(anonymous.post("/users", signUpBody(email, uniqueNickname())).status()).isEqualTo(201);
        assertThat(anonymous.post("/email-verifications", Map.of("token", mailbox.verificationToken(email)))
                        .status())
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
