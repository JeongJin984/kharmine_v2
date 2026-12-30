package com.kharmine.core.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.identity.WithdrawalService;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import com.kharmine.core.support.TestWorker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** AUTH-07·AT-60 탈퇴, AT-78·AT-80의 탈퇴 부분 (ADR 0015). 배치로 도는 경로는 worker의 WorkerMaintenanceIT가 본다. */
class WithdrawalAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JobQueue queue;

    @Autowired
    MarketDataStore marketData;

    @Autowired
    Ids ids;

    @Autowired
    PortfolioEvaluator evaluator;

    @Autowired
    RecalculationRequests recalculations;

    @Autowired
    BadgeService badges;

    @Autowired
    WithdrawalService withdrawals;

    TestWorker worker;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("DELETE FROM price_fetch_inflight").update();
        jdbc.sql("DELETE FROM price_current").update();
        worker = new TestWorker(queue, marketData, ids, clock, evaluator, recalculations, badges);
    }

    // --- 도우미 ---

    private UUID userId(String email) {
        return UuidV7.fromBytes(
                jdbc.sql("SELECT id FROM app_user WHERE email = ?").param(email).query(byte[].class).single());
    }

    private int count(String sql, UUID user) {
        return jdbc.sql(sql).param(UuidV7.toBytes(user)).query(Integer.class).single();
    }

    private String status(UUID user) {
        return jdbc.sql("SELECT account_status FROM app_user WHERE id = ?")
                .param(UuidV7.toBytes(user)).query(String.class).single();
    }

    private static ApiClient.Response withdraw(ApiClient client) {
        return client.send("POST", "/me/withdrawal-requests", null, Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static void reauthenticate(ApiClient client) {
        assertThat(client.post("/reauthentications", Map.of("password", PASSWORD)).status()).isLessThan(300);
    }

    private static ApiClient.Response ok(ApiClient.Response response) {
        assertThat(response.status()).as(response.body().toString()).isBetween(200, 299);
        return response;
    }

    private static Map<String, String> key() {
        return Map.of("Idempotency-Key", LedgerFixture.key());
    }

    /** 원장·배정·계획·평가·점검·추가 리포트·라벨·차단·글까지 가진 사용자. 글 ID를 돌려준다. */
    private String fullUser(ApiClient client, String otherProfileId) {
        String account = LedgerFixture.userALedger(client)[0];
        ok(client.post("/market-data/refreshes", Map.of("scope", "ASSETS", "trigger", "PAGE_OPEN")));
        worker.drain();
        String portfolio = ok(client.send("POST", "/portfolios", Map.of("name", "비밀 포트폴리오", "description", "비밀 설명"), key()))
                .data().path("portfolioId").asString();
        List<String> slots = new ArrayList<>();
        ok(client.get("/asset-slots?accountId=" + account)).data().path("items")
                .forEach(slot -> slots.add(slot.path("assetSlotId").asString()));
        ok(client.send("POST", "/portfolios/" + portfolio + "/allocations", Map.of("assetSlotIds", slots), key()));
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("targets", List.of(Map.of("key", "SECURITY:" + LedgerFixture.X, "targetWeightPct", "100")));
        plan.put("reportTitle", "비밀 계획");
        plan.put("reportSummary", "비밀 요약");
        plan.put("thesisMarkdown", "## 비밀 목차\n본문");
        plan.put("changeReason", "비밀 이유");
        String draftPath = "/portfolios/" + portfolio + "/plan-draft";
        ApiClient.Response saved = ok(client.send("PUT", draftPath, plan, Map.of("If-Match", client.get(draftPath).etag())));
        ok(client.send("POST", "/portfolios/" + portfolio + "/plans", null,
                Map.of("If-Match", saved.etag(), "Idempotency-Key", LedgerFixture.key())));
        worker.drain();
        ok(client.send("POST", "/portfolios/" + portfolio + "/reviews",
                Map.of("decision", "KEEP", "supportingEvidenceMarkdown", "비밀 근거"), key()));
        String report = ok(client.send("POST", "/portfolios/" + portfolio + "/reports",
                        Map.of("template", "ANALYSIS", "tags", List.of("비밀태그")), key()))
                .data().path("report").path("reportId").asString();
        ApiClient.Response draft = ok(client.send("PUT", "/reports/" + report + "/draft",
                Map.of("reportTitle", "비밀 리포트", "bodyMarkdown", "비밀 본문"),
                Map.of("If-Match", client.get("/reports/" + report + "/draft").etag())));
        ok(client.send("POST", "/reports/" + report + "/revisions", null,
                Map.of("If-Match", draft.etag(), "Idempotency-Key", LedgerFixture.key())));
        ok(client.send("PUT", "/me/badge-preferences", Map.of("enabled", true, "hiddenInstrumentIds", List.of()),
                Map.of("If-Match", client.get("/me/badge-preferences").etag())));
        ok(client.send("PUT", "/me/blocks/" + otherProfileId, null, Map.of()));
        return ok(client.send("POST", "/posts", Map.of("tags", List.of("종목"), "instrumentId", LedgerFixture.X.toString(),
                        "title", "남는 글", "bodyMarkdown", "남는 본문"), key()))
                .data().path("postId").asString();
    }

    private String profileId(UUID user) {
        return UuidV7.fromBytes(jdbc.sql("SELECT id FROM public_profile WHERE user_id = ?")
                .param(UuidV7.toBytes(user)).query(byte[].class).single()).toString();
    }

    // --- 테스트 ---

    @Test
    @DisplayName("AT-60 탈퇴 요청: 재인증 필요, 세션·라벨 즉시 중단, 삭제 작업 생성, 처리 전 재가입 불가")
    void at60_requestStopsLabelsAndSessionsAndCreatesTheDeletionJob() {
        String readerEmail = verifiedUser();
        ApiClient reader = loggedIn(readerEmail);
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        ApiClient otherDevice = loggedIn(email);
        UUID user = userId(email);
        String post = fullUser(client, profileId(userId(verifiedUser())));
        assertThat(reader.get("/posts/" + post).data().path("badges").size()).isPositive();

        clock.advance(java.time.Duration.ofMinutes(6));
        ApiClient.Response refused = withdraw(client);
        assertThat(refused.status()).as(refused.body().toString()).isEqualTo(403);
        assertThat(refused.errorCode()).isEqualTo("REAUTHENTICATION_REQUIRED");
        assertThat(status(user)).isEqualTo("ACTIVE");

        reauthenticate(client);
        assertThat(client.post("/me/withdrawal-requests", null).status()).as("Idempotency-Key 누락").isEqualTo(400);
        ApiClient.Response accepted = withdraw(client);
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(202);
        assertThat(accepted.header("Location")).startsWith("/api/v1/me/jobs/");
        assertThat(accepted.data().path("status").asString()).isEqualTo("REQUESTED");

        assertThat(status(user)).isEqualTo("WITHDRAWAL_PENDING");
        assertThat(client.get("/me").status()).isEqualTo(401);
        assertThat(otherDevice.get("/me").status()).isEqualTo(401);
        assertThat(count("SELECT COUNT(*) FROM SPRING_SESSION s WHERE s.PRINCIPAL_NAME = BIN_TO_UUID(?)", user)).isZero();
        assertThat(reader.get("/posts/" + post).data().path("badges").size()).isZero();
        assertThat(count("SELECT COUNT(*) FROM badge_snapshot WHERE user_id = ?", user)).isZero();
        assertThat(count("""
                SELECT COUNT(*) FROM account_deletion_request d JOIN job_request r ON r.id = d.job_request_id
                JOIN job_task t ON t.job_request_id = r.id
                WHERE d.user_id = ? AND r.job_type = 'ACCOUNT_DELETION' AND r.trigger_source = 'SYSTEM'
                  AND r.execution_mode = 'SPRING_BATCH' AND r.status = 'QUEUED' AND t.target_type = 'USER'
                """, user)).isEqualTo(1);

        // 처리 중: 로그인할 수 없고, 같은 이메일로 새 계정이 생기지 않는다.
        ApiClient.Response login = browser().post("/sessions", Map.of("email", email, "password", PASSWORD));
        assertThat(login.errorCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThatThrownBy(() -> invite(email, uniqueNickname())).isInstanceOf(DomainException.class);
        assertThat(userId(email)).isEqualTo(user);
    }

    @Test
    @DisplayName("AT-60·78·80 삭제 처리: 금융 기록은 사라지고 뼈대만 남으며, 운영자가 같은 이메일로 새 계정을 만들 수 있다")
    void at60_erasureLeavesOnlyTheSkeleton() {
        String bystanderEmail = verifiedUser();
        ApiClient bystander = loggedIn(bystanderEmail);
        UUID other = userId(bystanderEmail);
        LedgerFixture.userALedger(bystander);

        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        UUID user = userId(email);
        String nickname = client.get("/me").data().path("nickname").asString();
        String post = fullUser(client, profileId(other));
        int portfolios = count("SELECT COUNT(*) FROM portfolio WHERE owner_user_id = ?", user);
        String ofPortfolio = " x JOIN portfolio p ON p.id = x.portfolio_id WHERE p.owner_user_id = ?";
        int plans = count("SELECT COUNT(*) FROM portfolio_plan_version" + ofPortfolio, user);
        int snapshots = count("SELECT COUNT(*) FROM portfolio_snapshot" + ofPortfolio, user);
        assertThat(List.of(portfolios, plans, snapshots)).allMatch(n -> n > 0);
        assertThat(count("SELECT COUNT(*) FROM portfolio_review" + ofPortfolio, user)).isEqualTo(1);

        // 삭제 전에 쌓여 있던 재계산 작업은 뒤늦게 돌아도 새 평가를 만들지 않아야 한다.
        client.post("/market-data/refreshes", Map.of("scope", "ASSETS", "trigger", "BUTTON"));
        reauthenticate(client);
        assertThat(withdraw(client).status()).isEqualTo(202);
        assertThat(withdrawals.erase(user)).isTrue();
        assertThat(withdrawals.erase(user)).as("두 번 돌아도 안전").isFalse();
        UUID portfolio = UuidV7.fromBytes(jdbc.sql("SELECT id FROM portfolio WHERE owner_user_id = ?")
                .param(UuidV7.toBytes(user)).query(byte[].class).single());
        assertThat(evaluator.recalculate(portfolio)).isEmpty();
        worker.drain();

        assertThat(status(user)).isEqualTo("WITHDRAWN");
        assertThat(count("""
                SELECT COUNT(*) FROM app_user WHERE id = ? AND email IS NULL AND email_normalized IS NULL
                  AND password_hash IS NULL
                """, user)).isEqualTo(1);
        for (String table : List.of("asset_account", "asset_slot", "ledger_entry", "portfolio_allocation", "report_tag",
                "portfolio_report", "portfolio_report_tag")) {
            assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE owner_user_id = ?", user)).as(table).isZero();
        }
        for (String table : List.of("badge_preference", "badge_hidden_instrument", "badge_snapshot", "verification_token",
                "user_session_activity")) {
            assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", user)).as(table).isZero();
        }
        assertThat(count("SELECT COUNT(*) FROM user_block WHERE blocker_user_id = ?", user)).isZero();
        assertThat(count("SELECT COUNT(*) FROM ledger_entry_revision WHERE created_by = ?", user)).isZero();
        assertThat(count("SELECT COUNT(*) FROM portfolio_report_revision WHERE created_by = ?", user)).isZero();
        for (String table : List.of("portfolio_review", "portfolio_plan_draft")) {
            assertThat(count("SELECT COUNT(*) FROM " + table + ofPortfolio, user)).as(table).isZero();
        }

        // 뼈대: 행 수는 그대로, 내용은 비어 있다.
        assertThat(count("""
                SELECT COUNT(*) FROM portfolio WHERE owner_user_id = ? AND name = '(삭제됨)' AND description IS NULL
                """, user)).isEqualTo(portfolios);
        assertThat(count("SELECT COUNT(*) FROM portfolio_plan_version" + ofPortfolio + """
                 AND x.report_title = '(삭제됨)' AND x.report_summary IS NULL AND x.change_reason = '(삭제됨)'
                AND JSON_LENGTH(x.outline_json) = 0
                """, user)).isEqualTo(plans);
        assertThat(count("""
                SELECT COUNT(*) FROM portfolio_target t JOIN portfolio_plan_version v ON v.id = t.plan_version_id
                JOIN portfolio p ON p.id = v.portfolio_id WHERE p.owner_user_id = ?
                """, user)).isZero();
        assertThat(count("SELECT COUNT(*) FROM portfolio_snapshot" + ofPortfolio + """
                 AND x.total_value_krw IS NULL AND x.known_value_krw IS NULL
                AND x.redaction_reason = 'USER_WITHDRAWN' AND x.redacted_at IS NOT NULL
                """, user)).isEqualTo(snapshots);
        for (String table : List.of("portfolio_snapshot_item", "valuation_input_reference")) {
            assertThat(count("SELECT COUNT(*) FROM " + table + " i JOIN portfolio_snapshot x ON x.id = i.snapshot_id "
                    + "JOIN portfolio p ON p.id = x.portfolio_id WHERE p.owner_user_id = ?", user)).as(table).isZero();
        }

        // 본문 파일은 모두 삭제 예약(30일).
        assertThat(count("SELECT COUNT(*) FROM report_object WHERE owner_user_id = ? AND status = 'DELETE_PENDING'", user))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM report_object WHERE owner_user_id = ? AND status <> 'DELETE_PENDING'", user))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'ACCOUNT_WITHDRAWAL_COMPLETE' "
                + "AND actor_type = 'SYSTEM' AND target_id = BIN_TO_UUID(?)", user)).isEqualTo(1);

        // 글은 닉네임과 함께 남고, 다른 사용자의 데이터는 그대로다.
        String readerEmail = verifiedUser();
        ApiClient.Response remaining = loggedIn(readerEmail).get("/posts/" + post);
        assertThat(remaining.status()).isEqualTo(200);
        assertThat(remaining.body().toString()).contains(nickname);
        assertThat(bystander.get("/accounts").data().path("items").size()).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM ledger_entry WHERE owner_user_id = ?", other)).isEqualTo(5);

        // 다시 쓰기: 운영자가 같은 이메일로 새 계정을 만든다. 이전 데이터와 이어지지 않고, 이전 닉네임은 쓸 수 없다.
        assertThatThrownBy(() -> invite(email, nickname))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.NICKNAME_CONFLICT));
        String link = invite(email, uniqueNickname());
        ok(browser().post("/password-resets", Map.of("token", link, "newPassword", PASSWORD)));
        ApiClient fresh = loggedIn(email);
        assertThat(userId(email)).isNotEqualTo(user);
        assertThat(fresh.get("/accounts").data().path("items").size()).isZero();
        assertThat(fresh.get("/portfolios").data().path("items").size()).isZero();
    }

    @Test
    @DisplayName("탈퇴를 요청하지 않은 계정은 삭제 작업이 와도 지우지 않는다")
    void erasureRefusesAccountsThatDidNotAskForIt() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        LedgerFixture.createAccount(client, "계좌");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> withdrawals.erase(userId(email)))
                .hasMessageContaining("탈퇴 처리 중인 계정이 아닙니다");
        assertThat(client.get("/accounts").data().path("items").size()).isEqualTo(1);
    }

    /** 사용자를 가리키는 컬럼이 늘면 이 테스트가 깨진다. 삭제 범위(ADR 0015)에 넣을지 정한 뒤 목록을 고친다. */
    @Test
    void everyColumnReferencingAUserIsCoveredByTheDeletionPolicy() {
        List<String> columns = jdbc.sql("""
                        SELECT CONCAT(table_name, '.', column_name) FROM information_schema.key_column_usage
                        WHERE table_schema = DATABASE() AND referenced_table_name = 'app_user'
                        """).query(String.class).list();
        assertThat(columns).containsExactlyInAnyOrder(
                // 지운다
                "asset_account.owner_user_id", "verification_token.user_id", "user_session_activity.user_id",
                "portfolio_review.created_by", "report_tag.owner_user_id", "portfolio_report_revision.created_by",
                "badge_preference.user_id", "badge_hidden_instrument.user_id", "badge_snapshot.user_id",
                "user_block.blocker_user_id", "ai_access_key.user_id",
                // 내용을 비운 뼈대나 삭제 예약으로 남는다
                "portfolio.owner_user_id", "portfolio_plan_version.created_by", "report_object.owner_user_id",
                "public_profile.user_id", "community_post.author_user_id", "community_comment.author_user_id",
                "account_deletion_request.user_id",
                // 남의 설정이거나 운영 기록이다(개인 데이터 없음). 운영 기록의 회원 열은 운영자 계정 분리(ADR 0039) 전의
                // 예전 행만 가리킨다. 새 기록은 operator_account를 가리키는 열에 쓴다.
                "user_block.blocked_user_id", "user_group_member.user_id", "community_report.reporter_user_id",
                "community_report.resolved_by", "job_operation.actor_user_id", "job_schedule_revision.actor_user_id",
                "market_data_setting.updated_by", "market_data_setting_revision.actor_user_id",
                "instrument_mapping_issue.resolved_by");
    }
}
