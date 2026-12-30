package com.kharmine.core.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** M1 필수 인수 테스트: AT-01~05, 09, 10 (TEST 4장·7장). */
class AuthAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    IamAdminService iamAdmin;

    @Test
    @DisplayName("AT-01 관리자가 만든 계정 → 링크로 비밀번호 설정 → 로그인. 가입·메일 엔드포인트는 없다")
    void at01_createdAccountSetsPasswordThenLogsIn() {
        String email = uniqueEmail();
        String nickname = uniqueNickname();
        ApiClient client = browser();

        // 가입 화면이 없다(ADR 0036). 없앤 엔드포인트는 아무것도 만들지 않는다.
        for (String removed : List.of(
                "/users", "/email-verifications", "/email-verification-requests", "/password-reset-requests")) {
            ApiClient.Response gone = client.post(removed, Map.of(
                    "email", email, "password", PASSWORD, "nickname", nickname, "token", "x"));
            assertThat(gone.status()).as(removed).isIn(401, 404);
        }
        assertThat(client.post("/sessions", Map.of("email", email, "password", PASSWORD)).status()).isEqualTo(401);

        String token = invite(email, nickname);
        ApiClient.Response set = client.post("/password-resets", Map.of("token", token, "newPassword", PASSWORD));
        assertThat(set.status()).isEqualTo(201);
        // 응답에 사용자 ID·이메일이 없다.
        assertThat(set.body().toString()).doesNotContain(email).doesNotContain("\"id\"");

        ApiClient.Response login = client.post("/sessions", Map.of("email", email, "password", PASSWORD));
        assertThat(login.status()).isEqualTo(201);
        assertThat(login.data().path("nickname").asString()).isEqualTo(nickname);

        ApiClient.Response me = client.get("/me");
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.data().path("email").asString()).isEqualTo(email);
        assertThat(me.data().path("accountStatus").asString()).isEqualTo("ACTIVE");
        assertThat(texts(me.data().path("permissions")))
                .contains("account:read:own", "portfolio:write:own", "post:create")
                .doesNotContain("admin:access", "iam:manage");
        assertThat(me.headers().firstValue("ETag")).hasValue("\"v" + me.data().path("version").asInt() + "\"");
        assertThat(me.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        // 응답 어디에도 비밀번호 해시가 없다.
        assertThat(me.body().toString()).doesNotContain("argon2").doesNotContain("passwordHash");
    }

    @Test
    @DisplayName("AT-02 비밀번호 설정 전·잘못된 비밀번호 거부, 실패 문구는 계정 존재 여부와 무관")
    void at02_passwordNotSetAndWrongPasswordRejected() {
        String email = uniqueEmail();
        ApiClient client = browser();
        invite(email, uniqueNickname());

        // 비밀번호를 정하기 전에는 어떤 비밀번호로도 로그인되지 않고, 없는 계정과 구분되지 않는다.
        ApiClient.Response notSet = client.post("/sessions", Map.of("email", email, "password", PASSWORD));
        assertThat(notSet.status()).isEqualTo(401);
        assertThat(notSet.errorCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(client.get("/me").status()).isEqualTo(401);

        ApiClient.Response wrongPassword =
                client.post("/sessions", Map.of("email", email, "password", "wrong password 123"));
        ApiClient.Response unknownAccount =
                client.post("/sessions", Map.of("email", uniqueEmail(), "password", PASSWORD));
        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(unknownAccount.status()).isEqualTo(401);
        assertThat(wrongPassword.errorCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(unknownAccount.body().path("error")).isEqualTo(wrongPassword.body().path("error"));
        assertThat(notSet.body().path("error")).isEqualTo(wrongPassword.body().path("error"));
        assertThat(client.get("/me").status()).isEqualTo(401);
    }

    @Test
    @DisplayName("AT-03 로그인 시 세션 회전, CSRF 토큰 재발급")
    void at03_sessionRotationAndCsrfReissue() {
        String email = verifiedUser();
        ApiClient client = browser();

        String csrfBeforeLogin = client.csrfToken();
        String sessionBeforeLogin = client.sessionCookie();
        assertThat(sessionBeforeLogin).isNotBlank();

        assertThat(client.sendWithCsrf(
                                "POST", "/sessions", Map.of("email", email, "password", PASSWORD), csrfBeforeLogin)
                        .status())
                .isEqualTo(201);

        // 세션 ID가 바뀐다(세션 고정 방지).
        assertThat(client.sessionCookie()).isNotBlank().isNotEqualTo(sessionBeforeLogin);

        // 로그인 전 토큰은 더 못 쓴다. 새로 받은 토큰은 된다.
        ApiClient.Response stale = client.sendWithCsrf(
                "PUT", "/me/password", Map.of("currentPassword", PASSWORD, "newPassword", PASSWORD), csrfBeforeLogin);
        assertThat(stale.status()).isEqualTo(403);
        assertThat(stale.errorCode()).isEqualTo("CSRF_INVALID");
        String csrfAfterLogin = client.csrfToken();
        assertThat(client.sendWithCsrf("DELETE", "/sessions/current", null, csrfAfterLogin).status())
                .isEqualTo(204);

        // 로그아웃 뒤에는 세션이 끝난다.
        assertThat(client.get("/me").status()).isEqualTo(401);
    }

    @Test
    @DisplayName("AT-04 CSRF 토큰 없는 변경 요청은 403")
    void at04_stateChangeWithoutCsrfIsForbidden() {
        ApiClient client = loggedIn(verifiedUser());

        for (String[] call : new String[][] {
            {"POST", "/reauthentications"}, {"PUT", "/me/password"}, {"PATCH", "/me"},
            {"DELETE", "/sessions/current"}, {"DELETE", "/me/sessions?scope=others"}
        }) {
            ApiClient.Response response = client.sendWithoutCsrf(call[0], call[1], Map.of("password", PASSWORD));
            assertThat(response.status()).as(call[0] + " " + call[1]).isEqualTo(403);
            assertThat(response.errorCode()).isEqualTo("CSRF_INVALID");
        }
        // 로그인 전 엔드포인트도 마찬가지다.
        assertThat(browser()
                        .sendWithoutCsrf("POST", "/password-resets", Map.of("token", "x", "newPassword", PASSWORD))
                        .status())
                .isEqualTo(403);
        // 거부된 요청은 아무것도 바꾸지 않았다.
        assertThat(client.get("/me").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("AT-05 타인 자원은 404")
    void at05_otherUsersResourceIsNotFound() {
        ApiClient alice = loggedIn(verifiedUser());
        ApiClient bob = loggedIn(verifiedUser());
        String aliceSessionId =
                alice.get("/me/sessions").data().path("items").get(0).path("sessionManagementId").asString();

        ApiClient.Response attempt = bob.delete("/me/sessions/" + aliceSessionId);
        ApiClient.Response missing = bob.delete("/me/sessions/" + UUID.randomUUID());

        assertThat(attempt.status()).isEqualTo(404);
        assertThat(attempt.errorCode()).isEqualTo("RESOURCE_NOT_FOUND");
        // 남의 것과 없는 것을 구분할 수 없다.
        assertThat(attempt.body().path("error")).isEqualTo(missing.body().path("error"));
        // 앨리스의 세션은 그대로다.
        assertThat(alice.get("/me").status()).isEqualTo(200);
        // 밥의 목록에는 밥의 세션만 있다.
        assertThat(bob.get("/me/sessions").data().path("items")).hasSize(1);
    }

    @Test
    @DisplayName("AT-09 비밀번호 설정 링크 재사용 거부, 새 링크를 내면 옛 링크 무효, 성공 시 전 세션 폐기")
    void at09_passwordLinkIsSingleUse() {
        String email = verifiedUser();
        ApiClient firstDevice = loggedIn(email);
        ApiClient secondDevice = loggedIn(email);
        ApiClient anonymous = browser();

        // 운영자가 링크를 두 번 내면 앞의 것은 못 쓴다.
        String replaced = passwordLink(email);
        String token = passwordLink(email);
        ApiClient.Response old = anonymous.post(
                "/password-resets", Map.of("token", replaced, "newPassword", "another passphrase 9999"));
        assertThat(old.status()).isEqualTo(422);
        assertThat(old.errorCode()).isEqualTo("TOKEN_INVALID");
        assertThat(firstDevice.get("/me").status()).isEqualTo(200);

        String newPassword = "a brand new passphrase 2026";
        assertThat(anonymous.post("/password-resets", Map.of("token", token, "newPassword", newPassword)).status())
                .isEqualTo(201);

        // 같은 토큰은 다시 못 쓴다.
        ApiClient.Response reuse =
                anonymous.post("/password-resets", Map.of("token", token, "newPassword", "another passphrase 9999"));
        assertThat(reuse.status()).isEqualTo(422);
        assertThat(reuse.errorCode()).isEqualTo("TOKEN_INVALID");

        // 기존 세션은 모두 끊겼다.
        assertThat(firstDevice.get("/me").status()).isEqualTo(401);
        assertThat(secondDevice.get("/me").status()).isEqualTo(401);

        // 옛 비밀번호는 안 되고 새 비밀번호만 된다(재사용 시도의 비밀번호도 적용되지 않았다).
        assertThat(anonymous.post("/sessions", Map.of("email", email, "password", PASSWORD)).status())
                .isEqualTo(401);
        assertThat(anonymous.post("/sessions", Map.of("email", email, "password", "another passphrase 9999"))
                        .status())
                .isEqualTo(401);
        assertThat(anonymous.post("/sessions", Map.of("email", email, "password", newPassword)).status())
                .isEqualTo(201);
    }

    @Test
    @DisplayName("AT-09 만료된 비밀번호 설정 링크 거부(24시간)")
    void at09_expiredPasswordLinkRejected() {
        String email = verifiedUser();
        ApiClient anonymous = browser();
        String stillValid = passwordLink(email);
        clock.advance(Duration.ofHours(23));
        assertThat(anonymous.post("/password-resets", Map.of("token", stillValid, "newPassword", PASSWORD)).status())
                .isEqualTo(201);

        String token = passwordLink(email);
        clock.advance(Duration.ofHours(24).plusMinutes(1));

        ApiClient.Response expired =
                anonymous.post("/password-resets", Map.of("token", token, "newPassword", "a brand new passphrase"));
        assertThat(expired.status()).isEqualTo(422);
        assertThat(expired.errorCode()).isEqualTo("TOKEN_INVALID");
    }

    @Test
    @DisplayName("AT-10 정지 사용자의 기존 세션은 다음 요청부터 거부")
    void at10_suspendedUsersExistingSessionRejected() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        UUID userId = UUID.fromString(client.get("/me").data().path("id").asString());
        UUID operator = operatorProvisioning
                .ensureActiveOperator(uniqueEmail(), uniqueNickname(), PASSWORD)
                .operatorId();

        iamAdmin.suspendUser(operator, userId, "테스트: 약관 위반", "req-at10");

        ApiClient.Response afterSuspension = client.get("/me");
        assertThat(afterSuspension.status()).isEqualTo(401);
        assertThat(afterSuspension.errorCode()).isEqualTo("AUTHENTICATION_REQUIRED");

        // 새로 로그인할 수도 없다.
        ApiClient.Response login = browser().post("/sessions", Map.of("email", email, "password", PASSWORD));
        assertThat(login.status()).isEqualTo(403);
        assertThat(login.errorCode()).isEqualTo("ACCOUNT_SUSPENDED");

        // 해제하면 다시 로그인할 수 있다. 끊긴 세션이 되살아나지는 않는다.
        iamAdmin.unsuspendUser(operator, userId, "테스트: 해제", "req-at10");
        assertThat(client.get("/me").status()).isEqualTo(401);
        assertThat(browser().post("/sessions", Map.of("email", email, "password", PASSWORD)).status())
                .isEqualTo(201);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
