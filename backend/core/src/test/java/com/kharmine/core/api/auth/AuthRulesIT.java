package com.kharmine.core.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 인수 테스트 밖의 인증 규칙 (SPEC 5장, REST_API 1장·2.1). */
class AuthRulesIT extends ApiIntegrationTest {

    @Autowired
    UserAccountStore users;

    @Autowired
    JdbcClient jdbc;

    @Test
    void signUpWithAnExistingEmailLooksTheSameAndSendsNothing() {
        String email = uniqueEmail();
        ApiClient client = browser();
        ApiClient.Response first = client.post("/users", signUpBody(email, uniqueNickname()));
        String firstToken = mailbox.verificationToken(email);
        int sentAfterFirst = mailbox.sentCount();

        ApiClient.Response second = client.post("/users", signUpBody(email.toUpperCase(), uniqueNickname()));

        assertThat(second.status()).isEqualTo(first.status()).isEqualTo(201);
        assertThat(second.data()).isEqualTo(first.data());
        assertThat(mailbox.sentCount()).isEqualTo(sentAfterFirst);
        // 먼저 가입한 사람의 토큰은 여전히 유효하다(남이 같은 이메일로 가입을 시도해도 방해받지 않는다).
        assertThat(client.post("/email-verifications", Map.of("token", firstToken)).status()).isEqualTo(201);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM app_user WHERE email_normalized = ?")
                        .param(email)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void nicknameIsUniqueAfterNormalization() {
        String nickname = uniqueNickname();
        ApiClient client = browser();
        assertThat(client.post("/users", signUpBody(uniqueEmail(), nickname)).status()).isEqualTo(201);

        ApiClient.Response conflict = client.post("/users", signUpBody(uniqueEmail(), nickname.toUpperCase()));

        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.errorCode()).isEqualTo("NICKNAME_CONFLICT");
    }

    @Test
    void signUpInputIsValidated() {
        ApiClient client = browser();
        String email = uniqueEmail();
        assertThat(client.post("/users", Map.of("email", email, "password", "short", "nickname", uniqueNickname()))
                        .status())
                .isEqualTo(400);
        assertThat(client.post("/users", Map.of("email", "not-an-email", "password", PASSWORD, "nickname", "ab"))
                        .status())
                .isEqualTo(400);
        assertThat(client.post("/users", Map.of("email", email, "password", PASSWORD, "nickname", "a")).status())
                .isEqualTo(400);
        assertThat(client.post("/users", Map.of("email", email, "password", PASSWORD, "nickname", "ab\u0000c"))
                        .status())
                .isEqualTo(400);
        assertThat(client.post("/users", Map.of("email", email)).errorCode()).isEqualTo("INVALID_REQUEST");
        // 비밀번호는 앞뒤 공백을 떼지 않는다: 공백을 포함해 12자면 통과한다.
        assertThat(client.post("/users", Map.of("email", email, "password", "  spaces ok  ", "nickname",
                                uniqueNickname()))
                        .status())
                .isEqualTo(201);
        assertThat(mailbox.verificationToken(email)).isNotNull();
    }

    @Test
    void verificationTokenExpiresAfter24HoursAndResendIssuesANewOne() {
        String email = uniqueEmail();
        ApiClient client = browser();
        client.post("/users", signUpBody(email, uniqueNickname()));
        String firstToken = mailbox.verificationToken(email);

        clock.advance(Duration.ofHours(24).plusMinutes(1));
        ApiClient.Response expired = client.post("/email-verifications", Map.of("token", firstToken));
        assertThat(expired.status()).isEqualTo(422);
        assertThat(expired.errorCode()).isEqualTo("TOKEN_INVALID");

        // 재발송 응답은 계정이 있든 없든 같다.
        ApiClient.Response resend = client.post("/email-verification-requests", Map.of("email", email));
        ApiClient.Response resendUnknown =
                client.post("/email-verification-requests", Map.of("email", uniqueEmail()));
        assertThat(resend.status()).isEqualTo(202);
        assertThat(resendUnknown.status()).isEqualTo(202);
        assertThat(resendUnknown.data()).isEqualTo(resend.data());

        String secondToken = mailbox.verificationToken(email);
        assertThat(secondToken).isNotEqualTo(firstToken);
        assertThat(client.post("/email-verifications", Map.of("token", secondToken)).status()).isEqualTo(201);
        // 확인 토큰도 일회용이다.
        assertThat(client.post("/email-verifications", Map.of("token", secondToken)).status()).isEqualTo(422);
    }

    @Test
    void tokensAreStoredOnlyAsHashes() {
        String email = uniqueEmail();
        browser().post("/users", signUpBody(email, uniqueNickname()));
        String token = mailbox.verificationToken(email);

        assertThat(jdbc.sql("SELECT COUNT(*) FROM verification_token WHERE token_hash = ?")
                        .param(token)
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT password_hash FROM app_user WHERE email_normalized = ?")
                        .param(email)
                        .query(String.class)
                        .single())
                .startsWith("$argon2id$")
                .contains("m=65536,t=3,p=1")
                .doesNotContain(PASSWORD);
    }

    @Test
    void repeatedLoginFailuresAreRateLimitedPerAccountWithoutLockingForever() {
        String email = verifiedUser();
        ApiClient attacker = browser();
        for (int i = 0; i < 10; i++) {
            assertThat(attacker.post("/sessions", Map.of("email", email, "password", "wrong password " + i))
                            .status())
                    .isEqualTo(401);
        }

        // 11번째부터는 맞는 비밀번호여도 막힌다.
        ApiClient.Response limited = attacker.post("/sessions", Map.of("email", email, "password", PASSWORD));
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.errorCode()).isEqualTo("RATE_LIMITED");
        long retryAfter = Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow());
        assertThat(retryAfter).isBetween(1L, 15 * 60L + 1);

        // 15분이 지나면 풀린다.
        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        assertThat(browser().post("/sessions", Map.of("email", email, "password", PASSWORD)).status())
                .isEqualTo(201);
    }

    @Test
    void accountStatusIsCheckedOnEveryRequestEvenIfTheSessionSurvives() {
        ApiClient client = loggedIn(verifiedUser());
        UUID userId = UUID.fromString(client.get("/me").data().path("id").asString());

        // 세션은 건드리지 않고 상태만 바꾼다.
        users.changeStatus(userId, AccountStatus.SUSPENDED);

        assertThat(client.get("/me").status()).isEqualTo(401);
        // 상태를 되돌려도 이미 끊긴 세션은 되살아나지 않는다.
        users.changeStatus(userId, AccountStatus.ACTIVE);
        assertThat(client.get("/me").status()).isEqualTo(401);
    }

    @Test
    void sessionEndsAtTheAbsoluteTimeoutEvenWhenActive() {
        ApiClient client = loggedIn(verifiedUser());
        assertThat(client.get("/me").status()).isEqualTo(200);

        clock.advance(Duration.ofHours(12).plusMinutes(1));

        assertThat(client.get("/me").status()).isEqualTo(401);
    }

    @Test
    void nicknameChangeNeedsTheCurrentVersion() {
        ApiClient client = loggedIn(verifiedUser());
        ApiClient.Response me = client.get("/me");
        String etag = me.headers().firstValue("ETag").orElseThrow();
        String newNickname = uniqueNickname();

        ApiClient.Response missing = client.patch("/me", Map.of("nickname", newNickname), Map.of());
        assertThat(missing.status()).isEqualTo(428);
        assertThat(missing.errorCode()).isEqualTo("PRECONDITION_REQUIRED");

        ApiClient.Response stale = client.patch("/me", Map.of("nickname", newNickname), Map.of("If-Match", "\"v999\""));
        assertThat(stale.status()).isEqualTo(412);
        assertThat(stale.errorCode()).isEqualTo("VERSION_CONFLICT");

        ApiClient.Response changed = client.patch("/me", Map.of("nickname", newNickname), Map.of("If-Match", etag));
        assertThat(changed.status()).isEqualTo(200);
        assertThat(changed.data().path("nickname").asString()).isEqualTo(newNickname);
        assertThat(changed.headers().firstValue("ETag").orElseThrow()).isNotEqualTo(etag);

        // 같은 ETag를 다시 쓰면 거부된다.
        assertThat(client.patch("/me", Map.of("nickname", uniqueNickname()), Map.of("If-Match", etag)).status())
                .isEqualTo(412);
        assertThat(client.get("/me").data().path("nickname").asString()).isEqualTo(newNickname);
    }

    @Test
    void ownSessionsCanBeListedAndEnded() {
        String email = verifiedUser();
        ApiClient laptop = loggedIn(email);
        ApiClient phone = loggedIn(email);
        ApiClient tablet = loggedIn(email);

        var items = laptop.get("/me/sessions").data().path("items");
        assertThat(items).hasSize(3);
        long current = 0;
        String otherId = null;
        for (var item : items) {
            assertThat(item.path("maskedIp").asString()).isEqualTo("127.0.0.*");
            assertThat(item.path("userAgentSummary").asString()).isEqualTo("Chrome · Windows");
            if (item.path("current").asBoolean()) {
                current++;
            } else if (otherId == null) {
                otherId = item.path("sessionManagementId").asString();
            }
        }
        assertThat(current).isEqualTo(1);
        // 세션 ID 원문(쿠키 값)은 응답에 없다.
        assertThat(items.toString()).doesNotContain(laptop.sessionCookie());

        assertThat(laptop.delete("/me/sessions/" + otherId).status()).isEqualTo(204);
        assertThat(laptop.get("/me/sessions").data().path("items")).hasSize(2);

        assertThat(laptop.delete("/me/sessions?scope=others").status()).isEqualTo(204);
        assertThat(laptop.get("/me").status()).isEqualTo(200);
        assertThat(phone.get("/me").status()).isEqualTo(401);
        assertThat(tablet.get("/me").status()).isEqualTo(401);
        assertThat(laptop.get("/me/sessions").data().path("items")).hasSize(1);
        assertThat(laptop.delete("/me/sessions").status()).isEqualTo(400);
    }

    @Test
    void passwordChangeNeedsTheCurrentPassword() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String newPassword = "changed passphrase 4242";

        assertThat(client.put("/me/password", Map.of("currentPassword", "not my password", "newPassword", newPassword))
                        .status())
                .isEqualTo(401);
        assertThat(client.put("/me/password", Map.of("currentPassword", PASSWORD, "newPassword", "short")).status())
                .isEqualTo(400);
        assertThat(client.put("/me/password", Map.of("currentPassword", PASSWORD, "newPassword", newPassword))
                        .status())
                .isEqualTo(204);

        assertThat(browser().post("/sessions", Map.of("email", email, "password", PASSWORD)).status())
                .isEqualTo(401);
        assertThat(browser().post("/sessions", Map.of("email", email, "password", newPassword)).status())
                .isEqualTo(201);
    }

    @Test
    void reauthenticationNeedsTheRightPasswordAndALogin() {
        ApiClient client = loggedIn(verifiedUser());

        assertThat(client.post("/reauthentications", Map.of("password", "wrong password 000")).status())
                .isEqualTo(401);
        ApiClient.Response ok = client.post("/reauthentications", Map.of("password", PASSWORD));
        assertThat(ok.status()).isEqualTo(201);
        assertThat(ok.data().path("validUntil").asString()).isNotBlank();
        assertThat(browser().post("/reauthentications", Map.of("password", PASSWORD)).status()).isEqualTo(401);
    }

    @Test
    void emailIsComparedCaseInsensitivelyAtLogin() {
        String email = verifiedUser();

        assertThat(browser().post("/sessions", Map.of("email", "  " + email.toUpperCase() + " ", "password", PASSWORD))
                        .status())
                .isEqualTo(201);
    }
}
