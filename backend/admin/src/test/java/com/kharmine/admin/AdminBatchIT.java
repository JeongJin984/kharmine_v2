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
import java.util.Map;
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
 * 배치 운영 화면 (admin WEB 2.6, SPEC A6): 수동 실행(재인증·사유), 같은 작업 중복 접수 거부, 취소·재시작의 상태 검사,
 * 실행 권한과 설정 권한의 분리, 스케줄·시세 설정 변경 이력과 버전 충돌. 실행 자체는 worker 테스트가 맡는다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "SESSION_COOKIE_SECURE=false")
class AdminBatchIT {

    private static final UUID INSTRUMENT_SYNC_SCHEDULE = UUID.fromString("018f0000-0000-7000-8000-000000000402");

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
        // 다른 테스트가 남긴 대기 중 작업이 "이미 진행 중" 판정에 섞이지 않게 한다.
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("""
                UPDATE job_request SET status = 'CANCELLED'
                WHERE status IN ('QUEUED', 'RUNNING', 'STOP_REQUESTED')
                """).update();
    }

    @Test
    @DisplayName("수동 실행은 재인증·사유가 필요하고, 같은 작업은 한 번만 접수되며, 시작 전에만 취소된다")
    void manualRunIsGuardedAndCanBeCancelledOnlyBeforeStart() {
        Account batch = accounts.accountWithRole("BATCH_OPERATOR");
        AdminBrowser browser = accounts.signedIn(batch);
        assertThat(browser.get("/admin/jobs/new").body()).contains("검증 전용으로 실행", "실제 반영 실행", "보유 종목");

        AdminBrowser.Page early = browser.submit("/admin/jobs/new", "/admin/jobs",
                Map.of("type", "INSTRUMENT_SYNC", "reason", "마스터 갱신", "dryRun", "false"));
        assertThat(URLDecoder.decode(early.location(), StandardCharsets.UTF_8)).contains("/admin/reauthenticate?returnTo=/admin/jobs/new");
        TestAccounts.reauthenticate(browser);

        AdminBrowser.Page created = browser.submit("/admin/jobs/new", "/admin/jobs",
                Map.of("type", "INSTRUMENT_SYNC", "reason", "마스터 갱신", "dryRun", "false"));
        String jobPage = created.location().replaceFirst("^https?://[^/]+", "");
        assertThat(jobPage).matches("/admin/jobs/[0-9a-f-]{36}");
        UUID requestId = UUID.fromString(jobPage.substring("/admin/jobs/".length()));
        String detail = browser.get(jobPage).body();
        assertThat(detail).contains("작업을 접수했습니다.", "종목 마스터 갱신", "QUEUED", "마스터 갱신", "SPRING_BATCH");
        assertThat(jdbc.sql("""
                        SELECT COUNT(*) FROM job_request
                        WHERE id = ? AND trigger_source = 'ADMIN' AND actor_type = 'OPERATOR' AND actor_operator_id = ?
                          AND actor_user_id IS NULL AND dry_run = FALSE
                        """)
                .params(UuidV7.toBytes(requestId), UuidV7.toBytes(batch.id())).query(Integer.class).single()).isEqualTo(1);
        assertThat(accounts.auditCount("JOB_MANUAL_RUN", requestId)).isEqualTo(1);

        // 같은 작업이 대기 중이면 다시 접수하지 않는다.
        browser.submit("/admin/jobs/new", "/admin/jobs",
                Map.of("type", "INSTRUMENT_SYNC", "reason", "또", "dryRun", "false"));
        assertThat(browser.get("/admin/jobs/new").body()).contains("JOB_ALREADY_RUNNING");

        // 시작 전이면 취소된다. 취소된 요청은 재시작할 수 없다.
        browser.submit(jobPage, jobPage + "/cancel", Map.of("reason", "잘못 눌렀음"));
        assertThat(browser.get(jobPage).body()).contains("작업을 취소했습니다.", "CANCELLED", "잘못 눌렀음");
        browser.submit(jobPage, jobPage + "/restart", Map.of("reason", "다시", "submitToken", UUID.randomUUID().toString()));
        assertThat(browser.get(jobPage).body()).contains("INVALID_JOB_STATE");

        // 형식이 틀린 대상·대상 없음은 폼 오류로 돌아온다.
        browser.submit("/admin/jobs/new", "/admin/jobs",
                Map.of("type", "BADGE_REBUILD", "targets", "not-an-id", "reason", "x", "dryRun", "true"));
        assertThat(browser.get("/admin/jobs/new").body()).contains("대상 ID 형식이 올바르지 않습니다.");
        browser.submit("/admin/jobs/new", "/admin/jobs",
                Map.of("type", "PRICE_SYNC", "scope", "LISTED", "targets", UUID.randomUUID().toString(), "reason", "x",
                        "dryRun", "true"));
        assertThat(browser.get("/admin/jobs/new").body()).contains("없는 종목이 1개 있습니다.");
    }

    @Test
    @DisplayName("batch:run만 있으면 스케줄을 볼 수만 있고 바꿀 수 없다(실행·설정 권한 분리)")
    void runPermissionCannotConfigure() {
        AdminBrowser browser = accounts.signedIn(accounts.accountWithRole("BATCH_OPERATOR"));
        TestAccounts.reauthenticate(browser);
        String list = browser.get("/admin/schedules").body();
        assertThat(list).contains("DAILY_PRICE_SYNC_KST", "읽기만 할 수 있습니다").doesNotContain("name=\"priceCacheTtlSeconds\"");
        String page = "/admin/schedules/" + INSTRUMENT_SYNC_SCHEDULE;
        assertThat(browser.get(page).body()).contains("읽기만 할 수 있습니다").doesNotContain("name=\"maxAttempts\"");
        assertThat(browser.submit(page, page, Map.of("version", "0", "enabled", "true", "localRunTime", "07:30",
                "maxAttempts", "5", "reason", "x")).status()).isEqualTo(403);
        assertThat(browser.submit("/admin/schedules", "/admin/schedules/market-data-setting", Map.of("version", "0",
                "priceCacheTtlSeconds", "30", "refreshButtonCooldownSeconds", "10", "reason", "x")).status()).isEqualTo(403);
    }

    @Test
    @DisplayName("스케줄·시세 설정 변경은 이력을 남기고, 낡은 버전은 VERSION_CONFLICT, 범위를 벗어나면 입력 오류")
    void configureSchedulesAndSettings() {
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);
        String page = "/admin/schedules/" + INSTRUMENT_SYNC_SCHEDULE;
        int configBefore = configVersion();
        String stale = version(admin.get(page).body());

        admin.submit(page, page, Map.of("version", stale, "enabled", "true", "localRunTime", "07:45", "maxAttempts", "4",
                "reason", "제공자 지연 대응"));
        String after = admin.get(page).body();
        assertThat(after).contains("스케줄을 바꿨습니다.", "제공자 지연 대응", "value=\"07:45\"");
        assertThat(configVersion()).isEqualTo(configBefore + 1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM job_schedule_revision WHERE schedule_id = ? AND config_version = ?")
                .params(UuidV7.toBytes(INSTRUMENT_SYNC_SCHEDULE), configBefore + 1).query(Integer.class).single())
                .isEqualTo(1);

        admin.submit(page, page, Map.of("version", stale, "enabled", "true", "localRunTime", "08:00", "maxAttempts", "2",
                "reason", "늦은 제출"));
        assertThat(admin.get(page).body()).contains("VERSION_CONFLICT", "value=\"07:45\"");

        admin.submit(page, page, Map.of("version", version(admin.get(page).body()), "enabled", "true",
                "localRunTime", "07:30", "maxAttempts", "9", "reason", "x"));
        assertThat(admin.get(page).body()).contains("최대 시도 횟수는 1~5회입니다.");

        // 원래 값으로 되돌린다(다른 테스트와 DB를 같이 쓴다).
        admin.submit(page, page, Map.of("version", version(admin.get(page).body()), "enabled", "true",
                "localRunTime", "07:30", "maxAttempts", "3", "reason", "원복"));

        String settingVersion = version(admin.get("/admin/schedules").body());
        admin.submit("/admin/schedules", "/admin/schedules/market-data-setting", Map.of("version", settingVersion,
                "priceCacheTtlSeconds", "700", "refreshButtonCooldownSeconds", "30", "reason", "x"));
        assertThat(admin.get("/admin/schedules").body()).contains("화면 시세 캐시는 30~600초입니다.");
        admin.submit("/admin/schedules", "/admin/schedules/market-data-setting", Map.of("version", settingVersion,
                "priceCacheTtlSeconds", "90", "refreshButtonCooldownSeconds", "30", "reason", "캐시 늘림"));
        assertThat(jdbc.sql("SELECT price_cache_ttl_seconds FROM market_data_setting").query(Integer.class).single())
                .isEqualTo(90);
        assertThat(admin.get("/admin/schedules").body()).contains("캐시 늘림");
        admin.submit("/admin/schedules", "/admin/schedules/market-data-setting", Map.of(
                "version", version(admin.get("/admin/schedules").body()),
                "priceCacheTtlSeconds", "60", "refreshButtonCooldownSeconds", "30", "reason", "원복"));
        assertThat(jdbc.sql("SELECT price_cache_ttl_seconds FROM market_data_setting").query(Integer.class).single())
                .isEqualTo(60);
    }

    @Test
    @DisplayName("작업 목록은 화면 갱신(PRICE_REFRESH)을 기본으로 숨기고, 상세에는 금액·보유가 없다")
    void listHidesPriceRefreshByDefault() {
        AdminBrowser browser = accounts.signedIn(accounts.accountWithRole("BATCH_OPERATOR"));
        UUID refresh = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO job_request (id, created_at, updated_at, version, job_type, trigger_source,
                            execution_mode, actor_type, status, priority, frozen_parameters, dry_run)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, 'PRICE_REFRESH', 'BUTTON', 'LIGHTWEIGHT',
                            'SYSTEM', 'SUCCEEDED', 10, JSON_OBJECT(), FALSE)
                        """)
                .param(UuidV7.toBytes(refresh))
                .update();
        String shortId = refresh.toString().substring(0, 8);
        assertThat(browser.get("/admin/jobs").body()).doesNotContain(shortId);
        assertThat(browser.get("/admin/jobs?type=PRICE_REFRESH").body()).contains(shortId);
        String detail = browser.get("/admin/jobs/" + refresh).body();
        assertThat(detail).contains("화면 시세 갱신").doesNotContain("평가액", "잔액", "₩");
        // 가벼운 작업은 재시작 대상이 아니다(새 요청을 만든다). 버튼도 없다.
        assertThat(detail).doesNotContain("/restart");
    }

    private int configVersion() {
        return jdbc.sql("SELECT config_version FROM job_schedule WHERE id = ?")
                .param(UuidV7.toBytes(INSTRUMENT_SYNC_SCHEDULE)).query(Integer.class).single();
    }

    private static String version(String body) {
        Matcher matcher = Pattern.compile("name=\"version\" value=\"(\\d+)\"").matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("No version field");
        }
        return matcher.group(1);
    }
}
