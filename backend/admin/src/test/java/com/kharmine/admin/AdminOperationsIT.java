package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.admin.support.TestAccounts;
import com.kharmine.admin.support.TestAccounts.Account;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.testsupport.KharmineMySql;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Admin 운영 화면(M5 phase 5a): 사용자·세션·신고·감사 로그와 폼 공통 처리(재인증·일회용 제출 토큰·사유·PRG).
 * 실제 MySQL·실제 HTTP·실제 세션으로 돈다 (admin TEST 2장).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "SESSION_COOKIE_SECURE=false")
class AdminOperationsIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @LocalServerPort
    int port;

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    OperatorProvisioningService operatorProvisioning;

    @Autowired
    LoginRateLimiter loginRateLimiter;

    @Autowired
    JdbcClient jdbc;

    TestAccounts accounts;

    @BeforeEach
    void setUp() {
        loginRateLimiter.reset();
        accounts = new TestAccounts(provisioning, operatorProvisioning, jdbc, port);
    }

    @Test
    @DisplayName("사용자 목록·상세는 이메일을 가리고 금융정보가 없다")
    void usersAreMaskedAndHaveNoFinancialData() {
        Account member = accounts.account(false);
        AdminBrowser admin = accounts.signedIn(accounts.account(true));

        String list = admin.get("/admin/users?q=" + member.nickname()).body();
        assertThat(list).contains(member.nickname()).doesNotContain(member.email());
        assertThat(list).contains(member.email().substring(0, 2) + "***@example.com");

        // 이메일은 전체가 같을 때만 찾는다(부분 일치로 이메일 목록을 훑을 수 없다).
        assertThat(admin.get("/admin/users?q=" + member.email()).body()).contains(member.nickname());
        assertThat(admin.get("/admin/users?q=" + member.email().substring(0, 15) + "@").body())
                .doesNotContain(member.nickname());

        AdminBrowser.Page detail = admin.get("/admin/users/" + member.id());
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.body()).contains(member.nickname()).doesNotContain(member.email())
                // 화면에는 "비밀번호 설정 링크" 폼(/password-link)이 있으므로 낱말이 아니라 비밀번호 값·해시를 본다.
                .doesNotContain("잔액", "평가액", "수량", "password_hash", "passwordHash", "$argon2",
                        TestAccounts.PASSWORD, "framework_session_ref");
        assertThat(admin.get("/admin/users/" + UUID.randomUUID()).status()).isEqualTo(404);
        assertThat(admin.get("/admin/users/not-a-uuid").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("정지는 재인증이 필요하고, 같은 제출 토큰은 한 번만 처리된다")
    void suspendNeedsReauthenticationAndRunsOncePerToken() {
        Account target = accounts.account(false);
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        String page = "/admin/users/" + target.id();

        // 재인증 전: 처리하지 않고 재인증 화면으로 보낸 뒤 이 화면으로 돌아오게 한다.
        AdminBrowser.Page early = admin.submit(page, page + "/suspend", Map.of("reason", "스팸 계정"));
        assertThat(early.status()).isEqualTo(302);
        assertThat(URLDecoder.decode(early.location(), StandardCharsets.UTF_8))
                .contains("/admin/reauthenticate?returnTo=" + page);
        assertThat(accounts.accountStatus(target.id())).isEqualTo("ACTIVE");

        TestAccounts.reauthenticate(admin);

        // 사유가 없으면 처리하지 않고 오류 코드와 함께 폼으로 돌아온다.
        AdminBrowser.Page noReason = admin.submit(page, page + "/suspend", Map.of("reason", " "));
        assertThat(noReason.location()).endsWith(page);
        assertThat(admin.get(page).body()).contains("사유를 입력해 주세요.", "INVALID_REQUEST");
        assertThat(accounts.accountStatus(target.id())).isEqualTo("ACTIVE");

        String body = admin.get(page).body();
        String token = AdminBrowser.submitToken(body);
        String csrf = AdminBrowser.csrf(body);
        Map<String, String> form = Map.of("reason", "스팸 계정", "submitToken", token);
        AdminBrowser.Page first = admin.post(page + "/suspend", form, csrf);
        assertThat(first.status()).isEqualTo(302);
        assertThat(first.location()).endsWith(page);
        assertThat(accounts.accountStatus(target.id())).isEqualTo("SUSPENDED");
        assertThat(admin.get(page).body()).contains("계정을 정지했습니다.");

        // 같은 토큰으로 다시 보내면(새로 고침·두 번 누름) 실행하지 않고 처리 결과 화면으로 보낸다.
        AdminBrowser.Page again = admin.post(page + "/suspend", form, csrf);
        assertThat(again.status()).isEqualTo(302);
        assertThat(again.location()).endsWith(page);
        assertThat(admin.get(page).body()).contains("이미 처리된 제출입니다.");
        assertThat(accounts.auditCount("USER_SUSPEND", target.id())).isEqualTo(1);

        AdminBrowser.Page unsuspend = admin.submit(page, page + "/unsuspend", Map.of("reason", "오탐"));
        assertThat(unsuspend.location()).endsWith(page);
        assertThat(accounts.accountStatus(target.id())).isEqualTo("ACTIVE");
        assertThat(accounts.auditCount("USER_UNSUSPEND", target.id())).isEqualTo(1);

        // CSRF 없는 폼 제출은 거부된다.
        assertThat(admin.post(page + "/suspend", Map.of("reason", "x"), null).status()).isEqualTo(403);
    }

    @Test
    @DisplayName("커뮤니티 제한은 기간·사유로 설정·해제하고 계정 상태는 바꾸지 않는다")
    void communityRestrictionIsSetAndCleared() {
        Account member = accounts.account(false);
        AdminBrowser moderator = accounts.signedIn(accounts.accountWithRole("MODERATOR"));
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        String page = "/admin/users/" + member.id();
        // MODERATOR는 사용자 화면(user:read)을 못 본다. 제한은 신고 화면의 작성자 제한 폼으로 건다.
        assertThat(moderator.get(page).status()).isEqualTo(403);
        UUID reportId = report(accounts.account(false), "POST", post(member, "제목", "도배 글"));
        String reportPage = "/admin/community-reports/" + reportId;

        String until = LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(3)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));
        AdminBrowser.Page set = moderator.submit(reportPage, page + "/community-restriction",
                Map.of("until", until, "reason", "도배", "returnTo", reportPage));
        assertThat(set.status()).isEqualTo(302);
        assertThat(set.location()).endsWith(reportPage);
        assertThat(moderator.get(reportPage).body()).contains("커뮤니티 제한을 설정했습니다.", "까지 제한 중");
        assertThat(restrictedUntil(member.id())).isNotNull();
        assertThat(accounts.accountStatus(member.id())).isEqualTo("ACTIVE");
        assertThat(admin.get(page).body()).contains("글·댓글 쓰기 제한");

        AdminBrowser.Page past = admin.submit(page, page + "/community-restriction",
                Map.of("until", "2020-01-01T00:00", "reason", "x"));
        assertThat(past.location()).endsWith(page);
        assertThat(admin.get(page).body()).contains("제한 종료 일시는 지금보다 뒤여야 합니다.");

        admin.submit(page, page + "/community-restriction/clear", Map.of("reason", "기간 단축"));
        assertThat(restrictedUntil(member.id())).isNull();
        assertThat(accounts.auditCount("USER_COMMUNITY_RESTRICT", member.id())).isEqualTo(1);
        assertThat(accounts.auditCount("USER_COMMUNITY_RESTRICTION_CLEAR", member.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("신고 처리: 공개 콘텐츠만 글자로 보이고, 숨김·복구·처리는 사유와 함께 감사 로그에 남는다")
    void reportsAreHandledWithoutEditingContent() {
        Account author = accounts.account(false);
        Account reporter = accounts.account(false);
        AdminBrowser moderator = accounts.signedIn(accounts.accountWithRole("MODERATOR"));
        UUID postId = post(author, "<script>alert(1)</script> 제목", "본문 <img src=x onerror=alert(1)>");
        UUID reportId = report(reporter, "POST", postId);
        String page = "/admin/community-reports/" + reportId;

        assertThat(moderator.get("/admin/community-reports").body()).contains(page);
        String detail = moderator.get(page).body();
        assertThat(detail).contains("&lt;script&gt;alert(1)&lt;/script&gt; 제목", "&lt;img src=x onerror=alert(1)&gt;")
                .doesNotContain("<script>alert(1)</script>").doesNotContain(author.email());

        moderator.submit(page, "/admin/posts/" + postId + "/hide", Map.of("reason", "광고", "returnTo", page));
        assertThat(postStatus(postId)).isEqualTo("HIDDEN");
        moderator.submit(page, "/admin/posts/" + postId + "/restore", Map.of("reason", "오탐", "returnTo", page));
        assertThat(postStatus(postId)).isEqualTo("VISIBLE");

        // 운영자는 내용을 고칠 수 없다: 수정 경로가 없다(AT-46 운영자 부분).
        AdminBrowser.Page edit = moderator.submit(page, "/admin/posts/" + postId,
                Map.of("title", "바꾼 제목", "reason", "x"));
        assertThat(edit.status()).isIn(404, 405);
        assertThat(postTitle(postId)).startsWith("<script>");

        moderator.submit(page, page + "/resolve", Map.of("reason", "숨김 후 복구, 경고"));
        assertThat(reportStatus(reportId)).isEqualTo("RESOLVED");
        moderator.submit(page, page + "/dismiss", Map.of("reason", "다시"));
        assertThat(reportStatus(reportId)).isEqualTo("RESOLVED");
        assertThat(moderator.get(page).body()).contains("이미 처리된 신고입니다.");

        // 작성자가 지운 글은 되살릴 수 없다.
        jdbc.sql("UPDATE community_post SET status = 'DELETED' WHERE id = ?").param(UuidV7.toBytes(postId)).update();
        moderator.submit(page, "/admin/posts/" + postId + "/restore", Map.of("reason", "복구", "returnTo", page));
        assertThat(postStatus(postId)).isEqualTo("DELETED");
        assertThat(moderator.get(page).body()).contains("작성자가 삭제한 글·댓글은 숨기거나 되살릴 수 없습니다.")
                .doesNotContain("onerror=alert(1)");

        assertThat(accounts.auditCount("COMMUNITY_POST_HIDE", postId)).isEqualTo(1);
        assertThat(accounts.auditCount("COMMUNITY_POST_RESTORE", postId)).isEqualTo(1);
        assertThat(accounts.auditCount("COMMUNITY_REPORT_RESOLVE", reportId)).isEqualTo(1);
    }

    @Test
    @DisplayName("세션 화면은 관리용 ID만 쓰고, 종료하면 그 세션은 다음 요청부터 끊긴다")
    void sessionsUseManagementIdsAndCanBeRevoked() {
        // 목록은 닉네임순 한 쪽만 보인다. 다른 테스트가 남긴 세션이 많으면 이 사용자가 다음 쪽으로 밀린다.
        jdbc.sql("DELETE FROM SPRING_SESSION").update();
        Account member = accounts.account(false);
        // 회원은 관리자 페이지에 로그인할 수 없으므로 서비스 쪽 세션을 직접 만든다(ADR 0039).
        String memberSession = accounts.memberSession(member);
        AdminBrowser admin = accounts.signedIn(accounts.account(true));

        String frameworkRef = jdbc.sql("SELECT framework_session_ref FROM user_session_activity WHERE user_id = ?")
                .param(UuidV7.toBytes(member.id()))
                .query(String.class)
                .single();
        UUID managementId = jdbc.sql("SELECT management_id FROM user_session_activity WHERE user_id = ?")
                .param(UuidV7.toBytes(member.id()))
                .query((rs, n) -> UuidV7.fromBytes(rs.getBytes(1)))
                .single();

        String sessions = admin.get("/admin/sessions").body();
        assertThat(sessions).contains(member.nickname()).doesNotContain(frameworkRef);
        assertThat(admin.get("/admin/sessions?online=true").body()).contains(member.nickname());

        admin.submit("/admin/sessions", "/admin/sessions/" + managementId + "/revoke", Map.of("reason", "도용 의심"));
        assertThat(accounts.sessionExists(memberSession)).isFalse();
        assertThat(admin.get("/admin/sessions").body()).doesNotContain(member.nickname());
        assertThat(accounts.auditCount("SESSION_REVOKE", managementId)).isEqualTo(1);
    }

    @Test
    @DisplayName("감사 로그는 keyset 커서로 넘겨도 중복·누락이 없다")
    void auditLogsPageWithoutDuplicates() {
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        String action = "TEST_PAGING_" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 60; i++) {
            jdbc.sql("""
                            INSERT INTO audit_log (id, occurred_at, actor_type, action, target_type, target_id, outcome)
                            VALUES (?, UTC_TIMESTAMP(6) - INTERVAL ? SECOND, 'SYSTEM', ?, 'TEST', ?, 'SUCCESS')
                            """)
                    .params(UuidV7.toBytes(UUID.randomUUID()), i % 7, action, "t" + i)
                    .update();
        }
        String first = admin.get("/admin/audit-logs?action=" + action).body();
        Set<String> seen = new HashSet<>(targets(first));
        assertThat(seen).hasSize(50);
        Matcher next = Pattern.compile("cursor=([A-Za-z0-9_-]+)").matcher(first);
        assertThat(next.find()).isTrue();
        String second = admin.get("/admin/audit-logs?action=" + action + "&cursor=" + next.group(1)).body();
        Set<String> rest = targets(second);
        assertThat(rest).hasSize(10).doesNotContainAnyElementsOf(seen);
        assertThat(second).doesNotContain("cursor=");
    }

    @Test
    @DisplayName("AT-100 공개 리포트를 숨기고 풀 수 있고, 비공개 리포트는 운영자에게 없는 것과 같다")
    void sharedReportsAreHiddenWithoutExposingPrivateOnes() {
        Account author = accounts.account(false);
        AdminBrowser moderator = accounts.signedIn(accounts.accountWithRole("MODERATOR"));
        String word = "w" + UUID.randomUUID().toString().substring(0, 8);
        UUID shared = portfolioReport(author, word + " <b>공개</b> 분석", "PUBLIC");
        UUID secret = portfolioReport(author, word + " 비공개 분석", "PRIVATE");
        String page = "/admin/shared-reports/" + shared;

        String list = moderator.get("/admin/shared-reports?q=" + word).body();
        assertThat(list).contains(page, "&lt;b&gt;공개&lt;/b&gt;", author.nickname())
                .doesNotContain("비공개 분석", secret.toString(), author.email(), "비밀 포트폴리오");
        assertThat(moderator.get("/admin/shared-reports/" + secret).status()).isEqualTo(404);
        moderator.submit(page, "/admin/shared-reports/" + secret + "/hide", Map.of("reason", "비공개 숨김 시도"));
        assertThat(hidden(secret)).isFalse();

        // 사유가 없으면 숨기지 않는다.
        moderator.submit(page, page + "/hide", Map.of("reason", " "));
        assertThat(hidden(shared)).isFalse();
        moderator.submit(page, page + "/hide", Map.of("reason", "광고"));
        assertThat(hidden(shared)).isTrue();
        assertThat(moderator.get(page).body()).contains("숨겼습니다", "숨김 풀기");
        assertThat(moderator.get("/admin/shared-reports?q=" + word).body()).doesNotContain(page);
        assertThat(moderator.get("/admin/shared-reports?status=HIDDEN&q=" + word).body()).contains(page);

        // 숨긴 뒤 작성자가 비공개로 돌리면 제목은 운영자에게도 안 보이지만, 숨김은 풀 수 있다.
        jdbc.sql("UPDATE portfolio_report SET visibility = 'PRIVATE' WHERE id = ?").param(UuidV7.toBytes(shared)).update();
        assertThat(moderator.get(page).body()).contains("작성자가 비공개로 돌렸거나").doesNotContain(word);
        moderator.submit(page, page + "/restore", Map.of("reason", "오탐"));
        assertThat(hidden(shared)).isFalse();
        assertThat(moderator.get(page).status()).isEqualTo(404);

        assertThat(accounts.auditCount("SHARED_REPORT_HIDE", shared)).isEqualTo(1);
        assertThat(accounts.auditCount("SHARED_REPORT_RESTORE", shared)).isEqualTo(1);
        assertThat(accounts.auditCount("SHARED_REPORT_HIDE", secret)).isZero();
    }

    // --- 도우미 ---

    private boolean hidden(UUID reportId) {
        return jdbc.sql("SELECT hidden_by_operator FROM portfolio_report WHERE id = ?")
                .param(UuidV7.toBytes(reportId))
                .query(Boolean.class)
                .single();
    }

    private UUID portfolioReport(Account author, String title, String visibility) {
        UUID portfolioId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO portfolio (id, created_at, updated_at, version, owner_user_id, name, base_currency,
                            status, state_generation)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, '비밀 포트폴리오', 'KRW', 'ACTIVE', 0)
                        """)
                .params(UuidV7.toBytes(portfolioId), UuidV7.toBytes(author.id()))
                .update();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO portfolio_report (id, created_at, updated_at, version, portfolio_id, owner_user_id,
                            status, visibility, latest_revision_no, latest_title, latest_published_at, sort_title,
                            has_unpublished_draft)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, ?, 'ACTIVE', ?, 1, ?, UTC_TIMESTAMP(6), ?,
                            FALSE)
                        """)
                .params(UuidV7.toBytes(id), UuidV7.toBytes(portfolioId), UuidV7.toBytes(author.id()), visibility,
                        title, title)
                .update();
        return id;
    }

    private static Set<String> targets(String body) {
        Set<String> found = new HashSet<>();
        Matcher matcher = Pattern.compile("<small>(t\\d+)</small>").matcher(body);
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }

    private UUID post(Account author, String title, String body) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO community_post (id, created_at, updated_at, version, author_user_id, public_profile_id,
                            title, body_markdown, status)
                        SELECT ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, user_id, id, ?, ?, 'VISIBLE'
                        FROM public_profile WHERE user_id = ?
                        """)
                .params(UuidV7.toBytes(id), title, body, UuidV7.toBytes(author.id()))
                .update();
        return id;
    }

    private UUID report(Account reporter, String targetType, UUID targetId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO community_report (id, reporter_user_id, target_type, target_id, reason_code, status,
                            created_at) VALUES (?, ?, ?, ?, 'SPAM', 'OPEN', UTC_TIMESTAMP(6))
                        """)
                .params(UuidV7.toBytes(id), UuidV7.toBytes(reporter.id()), targetType, UuidV7.toBytes(targetId))
                .update();
        return id;
    }

    private String postStatus(UUID postId) {
        return jdbc.sql("SELECT status FROM community_post WHERE id = ?").param(UuidV7.toBytes(postId))
                .query(String.class).single();
    }

    private String postTitle(UUID postId) {
        return jdbc.sql("SELECT title FROM community_post WHERE id = ?").param(UuidV7.toBytes(postId))
                .query(String.class).single();
    }

    private String reportStatus(UUID reportId) {
        return jdbc.sql("SELECT status FROM community_report WHERE id = ?").param(UuidV7.toBytes(reportId))
                .query(String.class).single();
    }

    private LocalDateTime restrictedUntil(UUID userId) {
        return jdbc.sql("SELECT community_restricted_until FROM app_user WHERE id = ?")
                .param(UuidV7.toBytes(userId))
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getObject(1, LocalDateTime.class)))
                .single()
                .orElse(null);
    }
}
