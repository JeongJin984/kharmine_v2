package com.kharmine.core.api.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.application.report.ReportObjects.GcResult;
import com.kharmine.common.application.report.ReportObjects.Reserved;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.FakeReportBodyStore;
import com.kharmine.core.support.LedgerFixture;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** M3 추가 리포트·태그·목록 인수 테스트 (TEST 4장): AT-71~78. */
class ReportAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    FakeReportBodyStore storage;

    @Autowired
    ReportObjects objects;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        storage.resetFaults();
    }

    // --- 도우미 ---

    private record User(ApiClient client, String email, String portfolioId) {
    }

    private User user() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        return new User(client, email, createPortfolio(client, "장기 성장"));
    }

    private static String createPortfolio(ApiClient client, String name) {
        ApiClient.Response response = client.send(
                "POST", "/portfolios", Map.of("name", name), Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("portfolioId").asString();
    }

    private static ApiClient.Response create(ApiClient client, String portfolioId, List<String> tags) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("template", "ANALYSIS");
        body.put("tags", tags);
        return client.send(
                "POST", "/portfolios/" + portfolioId + "/reports", body,
                Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static String createOk(ApiClient client, String portfolioId, String... tags) {
        ApiClient.Response response = create(client, portfolioId, List.of(tags));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("report").path("reportId").asString();
    }

    private static ApiClient.Response saveDraft(ApiClient client, String reportId, String title, String body) {
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("reportTitle", title);
        draft.put("reportSummary", "요약");
        draft.put("bodyMarkdown", body);
        return client.send(
                "PUT", "/reports/" + reportId + "/draft", draft,
                Map.of("If-Match", client.get("/reports/" + reportId + "/draft").etag()));
    }

    private static ApiClient.Response publish(ApiClient client, String reportId, String etag, String key) {
        return client.send(
                "POST", "/reports/" + reportId + "/revisions", null, Map.of("If-Match", etag, "Idempotency-Key", key));
    }

    private static int publishOk(ApiClient client, String reportId, String title, String body) {
        ApiClient.Response saved = saveDraft(client, reportId, title, body);
        assertThat(saved.status()).as(saved.body().toString()).isEqualTo(200);
        ApiClient.Response published = publish(client, reportId, saved.etag(), LedgerFixture.key());
        assertThat(published.status()).as(published.body().toString()).isEqualTo(201);
        return published.data().path("revisionNumber").asInt();
    }

    /** 현금 100% 계획을 발행한다(원장이 없어도 된다). 발행한 버전 번호를 돌려준다. */
    private static int publishPlan(ApiClient client, String portfolioId, String title, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("targets", List.of(Map.of("key", "CASH:KRW", "targetWeightPct", "100")));
        body.put("reportTitle", title);
        body.put("thesisMarkdown", "## 투자 목적\n현금 보유");
        body.put("changeReason", reason);
        ApiClient.Response saved = client.send(
                "PUT", "/portfolios/" + portfolioId + "/plan-draft", body,
                Map.of("If-Match", client.get("/portfolios/" + portfolioId + "/plan-draft").etag()));
        assertThat(saved.status()).as(saved.body().toString()).isEqualTo(200);
        ApiClient.Response published = client.send(
                "POST", "/portfolios/" + portfolioId + "/plans", null,
                Map.of("If-Match", saved.etag(), "Idempotency-Key", LedgerFixture.key()));
        assertThat(published.status()).as(published.body().toString()).isEqualTo(201);
        return published.data().path("versionNumber").asInt();
    }

    private static List<String> ids(JsonNode list) {
        List<String> result = new ArrayList<>();
        list.path("items").forEach(item -> result.add(item.path("reportId").asString()));
        return result;
    }

    private static String tagId(ApiClient client, String name) {
        for (JsonNode tag : client.get("/report-tags").data().path("items")) {
            if (tag.path("name").asString().equals(name)) {
                return tag.path("tagId").asString();
            }
        }
        throw new AssertionError("no tag " + name);
    }

    private UUID userId(String email) {
        return UuidV7.fromBytes(
                jdbc.sql("SELECT id FROM app_user WHERE email = ?").param(email).query(byte[].class).single());
    }

    // --- 테스트 ---

    @Test
    void at71_thesisIsPinnedAndReportsAreNewestPublishedFirstWithUnpublishedLast() {
        User u = user();
        String base = "/portfolios/" + u.portfolioId() + "/reports";
        // 계획이 없으면 고정 카드도 없다.
        assertThat(u.client().get(base).data().path("pinned").isNull()).isTrue();
        publishPlan(u.client(), u.portfolioId(), "2026 투자 논리", null);

        String first = createOk(u.client(), u.portfolioId());
        String draftOnly = createOk(u.client(), u.portfolioId());
        String second = createOk(u.client(), u.portfolioId());
        String third = createOk(u.client(), u.portfolioId());
        publishOk(u.client(), first, "첫 리포트", "## 요약\n하나");
        clock.advance(Duration.ofSeconds(2));
        publishOk(u.client(), second, "둘째 리포트", "## 요약\n둘");
        clock.advance(Duration.ofSeconds(2));
        publishOk(u.client(), third, "셋째 리포트", "## 요약\n셋");
        saveDraft(u.client(), draftOnly, "아직 초안", "작성 중");

        JsonNode list = u.client().get(base).data();

        // 맨 위 고정 = 현재 계획의 투자 논리.
        assertThat(list.path("pinned").path("title").asString()).isEqualTo("2026 투자 논리");
        assertThat(list.path("pinned").path("versionNumber").asInt()).isEqualTo(1);
        // 최근 발행순, 미발행은 맨 뒤.
        assertThat(ids(list)).containsExactly(third, second, first, draftOnly);
        JsonNode newest = list.path("items").get(0);
        assertThat(newest.path("title").asString()).isEqualTo("셋째 리포트");
        assertThat(newest.path("latestRevisionNumber").asInt()).isEqualTo(1);
        assertThat(newest.path("planVersionNumberAtPublish").asInt()).isEqualTo(1);
        assertThat(newest.path("hasUnpublishedDraft").asBoolean()).isFalse();
        JsonNode unpublished = list.path("items").get(3);
        assertThat(unpublished.path("title").asString()).isEqualTo("아직 초안");
        assertThat(unpublished.path("latestRevisionNumber").isNull()).isTrue();
        assertThat(unpublished.path("hasUnpublishedDraft").asBoolean()).isTrue();
        // 목록에는 본문·목차가 없다.
        assertThat(list.toString()).doesNotContain("bodyMarkdown", "outline");

        // 발행본이 없으면 뷰어는 latestRevision이 null이다(초안 미리보기만 된다).
        JsonNode view = u.client().get("/reports/" + draftOnly).data();
        assertThat(view.path("latestRevision").isNull()).isTrue();
        // 전체 목록에도 같은 리포트가 나오고 포트폴리오 이름이 붙는다.
        JsonNode all = u.client().get("/reports").data();
        assertThat(ids(all)).containsExactly(third, second, first, draftOnly);
        assertThat(all.path("pinned").isNull()).isTrue();
        assertThat(all.path("items").get(0).path("portfolioName").asString()).isEqualTo("장기 성장");

        // 뷰어: 리비전 본문·목차·작성 당시 계획.
        JsonNode viewed = u.client().get("/reports/" + third).data().path("latestRevision");
        assertThat(viewed.path("bodyMarkdown").asString()).isEqualTo("## 요약\n셋");
        assertThat(viewed.path("outline").get(0).path("anchor").asString()).isEqualTo("sec-1");
        assertThat(viewed.path("planVersionNumberAtPublish").asInt()).isEqualTo(1);
        assertThat(u.client().get("/reports/" + third).toString())
                .doesNotContain("valueKrw", "currentWeightPct", "driftPp", "targetWeightPct");
    }

    @Test
    void at72_reportsNeverChangeTargetsOrValuationAndRevisionsAreImmutable() {
        User u = user();
        publishPlan(u.client(), u.portfolioId(), "계획", null);
        JsonNode portfolioBefore = u.client().get("/portfolios/" + u.portfolioId()).data();
        JsonNode plansBefore = u.client().get("/portfolios/" + u.portfolioId() + "/plans").data();
        long snapshotsBefore = jdbc.sql("SELECT COUNT(*) FROM portfolio_snapshot").query(Long.class).single();
        long jobsBefore = jdbc.sql("SELECT COUNT(*) FROM job_request WHERE job_type = 'PORTFOLIO_RECALCULATE'")
                .query(Long.class)
                .single();

        String report = createOk(u.client(), u.portfolioId(), "분석");
        assertThat(publishOk(u.client(), report, "분석 1", "## 요약\n처음")).isEqualTo(1);
        // 태그 변경은 리비전을 만들지 않는다.
        String etag = u.client().get("/reports/" + report).etag();
        ApiClient.Response retagged = u.client().send(
                "PATCH", "/reports/" + report,
                Map.of("tags", List.of("분석", "반도체"), "instrumentIds", List.of(LedgerFixture.X.toString())),
                Map.of("If-Match", etag));
        assertThat(retagged.status()).as(retagged.body().toString()).isEqualTo(200);
        assertThat(retagged.etag()).isNotEqualTo(etag);
        assertThat(retagged.data().path("report").path("tags")).hasSize(2);
        assertThat(retagged.data().path("report").path("instruments").get(0).path("symbol").asString())
                .isEqualTo("KHX");
        assertThat(u.client().get("/reports/" + report + "/revisions").data().path("items")).hasSize(1);

        // 목표·평가·스냅샷·재계산 요청은 그대로다.
        assertThat(u.client().get("/portfolios/" + u.portfolioId()).data().path("items"))
                .isEqualTo(portfolioBefore.path("items"));
        assertThat(u.client().get("/portfolios/" + u.portfolioId() + "/plans").data()).isEqualTo(plansBefore);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM portfolio_snapshot").query(Long.class).single())
                .isEqualTo(snapshotsBefore);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM job_request WHERE job_type = 'PORTFOLIO_RECALCULATE'")
                        .query(Long.class)
                        .single())
                .isEqualTo(jobsBefore);

        // 계획이 바뀐 뒤 새로 발행하면 r2에는 새 계획이, r1에는 당시 계획이 남는다.
        JsonNode firstRevision = u.client().get("/reports/" + report + "?revision=1").data().path("latestRevision");
        assertThat(publishPlan(u.client(), u.portfolioId(), "계획 2", "계획을 고칩니다")).isEqualTo(2);
        assertThat(publishOk(u.client(), report, "분석 2", "## 요약\n고침")).isEqualTo(2);

        JsonNode latest = u.client().get("/reports/" + report).data().path("latestRevision");
        assertThat(latest.path("revisionNumber").asInt()).isEqualTo(2);
        assertThat(latest.path("planVersionNumberAtPublish").asInt()).isEqualTo(2);
        assertThat(latest.path("previousRevisionNumber").asInt()).isEqualTo(1);
        JsonNode stillFirst = u.client().get("/reports/" + report + "?revision=1").data().path("latestRevision");
        assertThat(stillFirst.path("bodyMarkdown").asString()).isEqualTo("## 요약\n처음");
        assertThat(stillFirst.path("title").asString()).isEqualTo("분석 1");
        assertThat(stillFirst.path("planVersionNumberAtPublish").asInt()).isEqualTo(1);
        assertThat(stillFirst.path("publishedAt")).isEqualTo(firstRevision.path("publishedAt"));
        assertThat(stillFirst.path("nextRevisionNumber").asInt()).isEqualTo(2);
        JsonNode revisions = u.client().get("/reports/" + report + "/revisions").data().path("items");
        assertThat(revisions).hasSize(2);
        assertThat(revisions.get(0).path("revisionNumber").asInt()).isEqualTo(2);
        assertThat(revisions.toString()).doesNotContain("bodyMarkdown");
        assertThat(u.client().get("/reports/" + report + "?revision=9").status()).isEqualTo(404);

        // 제목 없이는 발행할 수 없다. 같은 초안을 두 번 발행할 수 없다.
        ApiClient.Response untitled = saveDraft(u.client(), report, null, "본문");
        assertThat(untitled.status()).isEqualTo(200);
        ApiClient.Response rejected = publish(u.client(), report, untitled.etag(), LedgerFixture.key());
        assertThat(rejected.status()).isEqualTo(422);
        assertThat(rejected.errorCode()).isEqualTo("REPORT_INVALID");
        ApiClient.Response titled = saveDraft(u.client(), report, "분석 3", "본문");
        assertThat(publish(u.client(), report, titled.etag(), LedgerFixture.key()).status()).isEqualTo(201);
        assertThat(publish(u.client(), report, titled.etag(), LedgerFixture.key()).status()).isEqualTo(412);
        assertThat(u.client().send("POST", "/reports/" + report + "/revisions", null,
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(428);
    }

    @Test
    void at73_limitsOnReportsAndTags() throws Exception {
        User u = user();
        List<String> created = new ArrayList<>();
        for (int i = 0; i < 99; i++) {
            created.add(createOk(u.client(), u.portfolioId()));
        }
        // 99개에서 동시에 두 개를 만들면 하나만 들어간다(100 초과 없음).
        ApiClient second = loggedIn(u.email());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ApiClient.Response>> futures = new ArrayList<>();
            for (ApiClient client : List.of(u.client(), second)) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return create(client, u.portfolioId(), List.of());
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<ApiClient.Response> future : futures) {
                statuses.add(future.get().status());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 422);
        } finally {
            pool.shutdownNow();
        }
        ApiClient.Response over = create(u.client(), u.portfolioId(), List.of());
        assertThat(over.status()).isEqualTo(422);
        assertThat(over.errorCode()).isEqualTo("REPORT_LIMIT_EXCEEDED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM portfolio_report WHERE portfolio_id = ? AND status <> 'DELETED'")
                        .param(UuidV7.toBytes(UUID.fromString(u.portfolioId())))
                        .query(Integer.class)
                        .single())
                .isEqualTo(100);
        // 삭제한 것은 세지 않는다. 다른 포트폴리오는 따로 센다.
        String victim = created.get(0);
        assertThat(u.client().send("DELETE", "/reports/" + victim, null,
                                Map.of("If-Match", u.client().get("/reports/" + victim).etag()))
                        .status())
                .isEqualTo(204);
        createOk(u.client(), u.portfolioId());
        createOk(u.client(), createPortfolio(u.client(), "다른 포트폴리오"));

        // 리포트당 태그 10개까지.
        List<String> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add("tag-" + i);
        }
        String other = createPortfolio(u.client(), "태그 한도");
        ApiClient.Response tooMany = create(u.client(), other, eleven);
        assertThat(tooMany.status()).isEqualTo(422);
        assertThat(tooMany.errorCode()).isEqualTo("TAG_LIMIT_EXCEEDED");
        // 실패한 요청은 태그를 남기지 않는다.
        assertThat(u.client().get("/report-tags").data().path("items")).isEmpty();

        // 사용자당 태그 200개까지.
        for (int report = 0; report < 20; report++) {
            List<String> ten = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                ten.add("t" + report + "-" + i);
            }
            assertThat(create(u.client(), other, ten).status()).isEqualTo(201);
        }
        assertThat(u.client().get("/report-tags").data().path("items")).hasSize(200);
        ApiClient.Response oneMore = create(u.client(), other, List.of("201번째"));
        assertThat(oneMore.status()).isEqualTo(422);
        assertThat(oneMore.errorCode()).isEqualTo("TAG_LIMIT_EXCEEDED");
        // 이미 있는 태그는 계속 쓸 수 있다.
        assertThat(create(u.client(), other, List.of("T0-0", "t1-1")).status()).isEqualTo(201);
        assertThat(u.client().get("/report-tags").data().path("items")).hasSize(200);
        // 관련 종목은 카탈로그에 있어야 한다.
        assertThat(u.client().send("POST", "/portfolios/" + other + "/reports",
                                Map.of("template", "BLANK", "instrumentIds", List.of(UUID.randomUUID().toString())),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(400);
    }

    @Test
    void at74_ownershipArchivedPortfolioAndDeletedReports() {
        User u = user();
        String report = createOk(u.client(), u.portfolioId(), "분석");
        publishOk(u.client(), report, "분석", "## 요약");
        String draftEtag = u.client().get("/reports/" + report + "/draft").etag();
        String etag = u.client().get("/reports/" + report).etag();

        // 남의 리포트는 어느 경로로도 404.
        ApiClient stranger = loggedIn(verifiedUser());
        assertThat(stranger.get("/reports/" + report).status()).isEqualTo(404);
        assertThat(stranger.get("/reports/" + report + "/draft").status()).isEqualTo(404);
        assertThat(stranger.get("/reports/" + report + "/revisions").status()).isEqualTo(404);
        assertThat(stranger.get("/portfolios/" + u.portfolioId() + "/reports").status()).isEqualTo(404);
        assertThat(stranger.send("PATCH", "/reports/" + report, Map.of("status", "ARCHIVED"),
                                Map.of("If-Match", etag))
                        .status())
                .isEqualTo(404);
        assertThat(stranger.send("PUT", "/reports/" + report + "/draft", Map.of("reportTitle", "x"),
                                Map.of("If-Match", draftEtag))
                        .status())
                .isEqualTo(404);
        assertThat(publish(stranger, report, draftEtag, LedgerFixture.key()).status()).isEqualTo(404);
        assertThat(stranger.send("DELETE", "/reports/" + report, null, Map.of("If-Match", etag)).status())
                .isEqualTo(404);
        assertThat(create(stranger, u.portfolioId(), List.of()).status()).isEqualTo(404);
        assertThat(ids(stranger.get("/reports").data())).isEmpty();

        // 보관·해제는 되돌릴 수 있고 목록 기본값에서는 숨는다.
        ApiClient.Response archived = u.client().send(
                "PATCH", "/reports/" + report, Map.of("status", "ARCHIVED"), Map.of("If-Match", etag));
        assertThat(archived.status()).isEqualTo(200);
        assertThat(ids(u.client().get("/reports").data())).doesNotContain(report);
        assertThat(ids(u.client().get("/reports?status=ARCHIVED").data())).containsExactly(report);
        assertThat(u.client().get("/reports/" + report).status()).isEqualTo(200);
        ApiClient.Response restored = u.client().send(
                "PATCH", "/reports/" + report, Map.of("status", "ACTIVE"), Map.of("If-Match", archived.etag()));
        assertThat(restored.status()).isEqualTo(200);
        assertThat(ids(u.client().get("/reports").data())).containsExactly(report);

        // 보관된 포트폴리오의 리포트는 읽기 전용이다.
        String portfolioEtag = u.client().get("/portfolios/" + u.portfolioId()).etag();
        assertThat(u.client().send("PATCH", "/portfolios/" + u.portfolioId(), Map.of("status", "ARCHIVED"),
                                Map.of("If-Match", portfolioEtag, "Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(200);
        String currentEtag = u.client().get("/reports/" + report).etag();
        String currentDraft = u.client().get("/reports/" + report + "/draft").etag();
        List<ApiClient.Response> writes = List.of(
                u.client().send("PATCH", "/reports/" + report, Map.of("tags", List.of("새 태그")),
                        Map.of("If-Match", currentEtag)),
                u.client().send("PUT", "/reports/" + report + "/draft", Map.of("reportTitle", "x"),
                        Map.of("If-Match", currentDraft)),
                publish(u.client(), report, currentDraft, LedgerFixture.key()),
                u.client().send("DELETE", "/reports/" + report, null, Map.of("If-Match", currentEtag)),
                create(u.client(), u.portfolioId(), List.of()));
        for (ApiClient.Response write : writes) {
            assertThat(write.status()).as(write.body().toString()).isEqualTo(409);
            assertThat(write.errorCode()).isEqualTo("PORTFOLIO_ARCHIVED");
        }
        assertThat(u.client().get("/reports/" + report).data().path("latestRevision").path("bodyMarkdown").asString())
                .isEqualTo("## 요약");

        // 삭제한 리포트는 조회되지 않는다.
        String active = createPortfolio(u.client(), "진행 중");
        String doomed = createOk(u.client(), active, "분석");
        publishOk(u.client(), doomed, "지울 리포트", "본문");
        assertThat(u.client().send("DELETE", "/reports/" + doomed, null, Map.of()).status()).isEqualTo(428);
        assertThat(u.client().send("DELETE", "/reports/" + doomed, null,
                                Map.of("If-Match", u.client().get("/reports/" + doomed).etag()))
                        .status())
                .isEqualTo(204);
        assertThat(u.client().get("/reports/" + doomed).status()).isEqualTo(404);
        assertThat(u.client().get("/reports/" + doomed + "/draft").status()).isEqualTo(404);
        assertThat(ids(u.client().get("/portfolios/" + active + "/reports").data())).isEmpty();
        assertThat(ids(u.client().get("/portfolios/" + active + "/reports?status=ARCHIVED").data())).isEmpty();
    }

    @Test
    void at75_tagsAreNormalizedFilteredAndManaged() {
        User u = user();
        String nfc = Normalizer.normalize("배당 café", Normalizer.Form.NFC);
        String nfd = Normalizer.normalize("배당 café", Normalizer.Form.NFD);
        assertThat(nfd).isNotEqualTo(nfc);

        String a = createOk(u.client(), u.portfolioId(), "Growth", nfc);
        // 공백·대소문자·NFD 표기가 달라도 같은 태그다.
        String b = createOk(u.client(), u.portfolioId(), "  growth  ");
        String c = createOk(u.client(), u.portfolioId(), nfd.replace(" ", "   ").toUpperCase(java.util.Locale.ROOT));
        String d = createOk(u.client(), u.portfolioId(), "GROWTH", "growth");

        JsonNode tags = u.client().get("/report-tags").data().path("items");
        assertThat(tags).hasSize(2);
        // 사용 횟수 많은 순. 표시는 처음 쓴 모양.
        assertThat(tags.get(0).path("name").asString()).isEqualTo("Growth");
        assertThat(tags.get(0).path("reportCount").asInt()).isEqualTo(3);
        assertThat(tags.get(1).path("name").asString()).isEqualTo(nfc);
        assertThat(tags.get(1).path("reportCount").asInt()).isEqualTo(2);
        // 같은 태그를 두 모양으로 적어도 하나만 붙는다.
        assertThat(u.client().get("/reports/" + d).data().path("report").path("tags")).hasSize(1);
        // 자동 완성: 접두 일치, 대소문자 무시.
        JsonNode suggested = u.client().get("/report-tags?q=GR").data().path("items");
        assertThat(suggested).hasSize(1);
        assertThat(suggested.get(0).path("name").asString()).isEqualTo("Growth");
        assertThat(u.client().get("/report-tags?q=%25").data().path("items")).isEmpty();

        String growth = tagId(u.client(), "Growth");
        String dividend = tagId(u.client(), nfc);
        String base = "/portfolios/" + u.portfolioId() + "/reports";
        // ALL은 교집합(기본), ANY는 합집합.
        assertThat(ids(u.client().get(base + "?tag=" + growth + "&tag=" + dividend).data())).containsExactly(a);
        assertThat(ids(u.client().get(base + "?tag=" + growth + "&tag=" + dividend + "&tagMatch=ALL").data()))
                .containsExactly(a);
        assertThat(ids(u.client().get(base + "?tag=" + growth + "&tag=" + dividend + "&tagMatch=ANY").data()))
                .containsExactlyInAnyOrder(a, b, c, d);
        assertThat(ids(u.client().get(base + "?tag=" + growth).data())).containsExactlyInAnyOrder(a, b, d);
        assertThat(ids(u.client().get("/reports?tag=" + dividend).data())).containsExactlyInAnyOrder(a, c);

        // 남의 tagId·portfolioId로 거르면 0건이다(있는지 알려 주지 않는다).
        User other = user();
        createOk(other.client(), other.portfolioId(), "Growth");
        String othersTag = tagId(other.client(), "Growth");
        assertThat(othersTag).isNotEqualTo(growth);
        assertThat(ids(u.client().get(base + "?tag=" + othersTag).data())).isEmpty();
        assertThat(ids(u.client().get(base + "?tag=" + othersTag + "&tagMatch=ANY").data())).isEmpty();
        assertThat(ids(u.client().get("/reports?portfolioId=" + other.portfolioId()).data())).isEmpty();
        assertThat(ids(u.client().get("/reports?portfolioId=" + u.portfolioId()).data())).hasSize(4);
        // 남의 태그는 고치거나 지울 수 없다.
        assertThat(u.client().send("PATCH", "/report-tags/" + othersTag, Map.of("name", "x"),
                                Map.of("If-Match", "\"v0\""))
                        .status())
                .isEqualTo(404);
        assertThat(u.client().send("DELETE", "/report-tags/" + othersTag, null, Map.of("If-Match", "\"v0\""))
                        .status())
                .isEqualTo(404);

        // 관련 종목 필터.
        assertThat(u.client().send("PATCH", "/reports/" + b,
                                Map.of("instrumentIds", List.of(LedgerFixture.Y.toString())),
                                Map.of("If-Match", u.client().get("/reports/" + b).etag()))
                        .status())
                .isEqualTo(200);
        assertThat(ids(u.client().get(base + "?instrumentId=" + LedgerFixture.Y).data())).containsExactly(b);

        // 이름 바꾸기: 이미 있는 이름(정규화 기준)이면 409, 합치지 않는다.
        ApiClient.Response conflict = u.client().send(
                "PATCH", "/report-tags/" + dividend, Map.of("name", " GROWTH "), Map.of("If-Match", "\"v0\""));
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.errorCode()).isEqualTo("TAG_CONFLICT");
        ApiClient.Response renamed = u.client().send(
                "PATCH", "/report-tags/" + dividend, Map.of("name", "인컴"), Map.of("If-Match", "\"v0\""));
        assertThat(renamed.status()).as(renamed.body().toString()).isEqualTo(200);
        assertThat(renamed.data().path("name").asString()).isEqualTo("인컴");
        // 리포트에 붙은 태그도 새 이름으로 보이고, 리비전은 생기지 않는다.
        assertThat(u.client().get("/reports/" + c).data().path("report").path("tags").get(0).path("name").asString())
                .isEqualTo("인컴");
        // 대소문자만 바꾸는 것은 같은 태그라 된다.
        assertThat(u.client().send("PATCH", "/report-tags/" + growth, Map.of("name", "GROWTH"),
                                Map.of("If-Match", "\"v0\""))
                        .status())
                .isEqualTo(200);
        // 금지 글자와 길이.
        for (String bad : List.of("#tag", "a,b", "줄\n바꿈", "", "가".repeat(31))) {
            assertThat(u.client().send("PATCH", "/report-tags/" + dividend, Map.of("name", bad),
                                    Map.of("If-Match", renamed.etag()))
                            .status())
                    .as(bad)
                    .isEqualTo(400);
        }

        // 태그 삭제: 리포트에서 떼고 리포트는 남긴다.
        assertThat(u.client().send("DELETE", "/report-tags/" + growth, null, Map.of("If-Match", "\"v0\"")).status())
                .isEqualTo(412);
        assertThat(u.client().send("DELETE", "/report-tags/" + growth, null, Map.of("If-Match", "\"v1\"")).status())
                .isEqualTo(204);
        assertThat(ids(u.client().get(base).data())).containsExactlyInAnyOrder(a, b, c, d);
        assertThat(u.client().get("/reports/" + b).data().path("report").path("tags")).isEmpty();
        assertThat(u.client().get("/reports/" + a).data().path("report").path("tags")).hasSize(1);
        assertThat(u.client().get("/report-tags").data().path("items")).hasSize(1);
    }

    @Test
    void at76_paginationHasNoDuplicatesOrGapsEvenWhenReportsChange() {
        User u = user();
        String base = "/portfolios/" + u.portfolioId() + "/reports";
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            String report = createOk(u.client(), u.portfolioId());
            // 제목 순서와 발행 순서를 서로 다르게 한다.
            publishOk(u.client(), report, String.format("리포트 %02d", (i * 7) % 25), "본문 " + i);
            all.add(report);
            clock.advance(Duration.ofMillis(1500));
        }

        for (String sort : List.of("-publishedAt", "-updatedAt", "title")) {
            String query = base + "?limit=10&sort=" + sort;
            JsonNode page1 = u.client().get(query).data();
            assertThat(page1.path("prevCursor").isNull()).as(sort).isTrue();
            assertThat(ids(page1)).hasSize(10);
            JsonNode page2 = u.client().get(query + "&cursor=" + page1.path("nextCursor").asString()).data();
            JsonNode page3 = u.client().get(query + "&cursor=" + page2.path("nextCursor").asString()).data();
            assertThat(ids(page2)).hasSize(10);
            assertThat(ids(page3)).hasSize(5);
            assertThat(page3.path("nextCursor").isNull()).isTrue();

            List<String> seen = new ArrayList<>(ids(page1));
            seen.addAll(ids(page2));
            seen.addAll(ids(page3));
            // 중복·누락 없음.
            assertThat(seen).as(sort).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(all);
            // 순서 확인.
            List<String> expected = new ArrayList<>(all);
            if (sort.equals("title")) {
                List<String> titles = new ArrayList<>();
                for (JsonNode page : List.of(page1, page2, page3)) {
                    page.path("items").forEach(item -> titles.add(item.path("title").asString()));
                }
                assertThat(titles).isSorted();
            } else {
                java.util.Collections.reverse(expected);
                assertThat(seen).as(sort).containsExactlyElementsOf(expected);
            }
            // 이전 쪽으로 돌아가면 같은 내용이다.
            JsonNode back = u.client().get(query + "&cursor=" + page2.path("prevCursor").asString()).data();
            assertThat(ids(back)).as(sort).containsExactlyElementsOf(ids(page1));
            JsonNode backFromLast = u.client().get(query + "&cursor=" + page3.path("prevCursor").asString()).data();
            assertThat(ids(backFromLast)).containsExactlyElementsOf(ids(page2));

            // 다른 조건에 cursor를 다시 쓰면 400.
            String cursor = page1.path("nextCursor").asString();
            for (String wrong : List.of(
                    base + "?limit=20&sort=" + sort + "&cursor=" + cursor,
                    base + "?limit=10&sort=" + sort + "&status=ARCHIVED&cursor=" + cursor,
                    base + "?limit=10&sort=" + (sort.equals("title") ? "-updatedAt" : "title") + "&cursor=" + cursor,
                    "/reports?limit=10&sort=" + sort + "&cursor=" + cursor,
                    base + "?limit=10&sort=" + sort + "&cursor=not-a-cursor")) {
                assertThat(u.client().get(wrong).status()).as(wrong).isEqualTo(400);
            }
        }
        // 다른 사용자가 내 cursor를 써도 400이다.
        String mine = u.client().get(base + "?limit=10").data().path("nextCursor").asString();
        User other = user();
        assertThat(other.client().get("/reports?limit=10&cursor=" + mine).status()).isEqualTo(400);
        assertThat(u.client().get(base + "?limit=15").status()).isEqualTo(400);
        assertThat(u.client().get(base + "?sort=random").status()).isEqualTo(400);

        // 넘기는 중에 새 리포트가 생기고 이미 본 리포트가 지워져도 중복·누락이 없다.
        String query = base + "?limit=10";
        JsonNode page1 = u.client().get(query).data();
        String added = createOk(u.client(), u.portfolioId());
        publishOk(u.client(), added, "넘기는 중에 발행", "본문");
        String removedSeen = ids(page1).get(3);
        String removedUnseen = all.get(0);
        for (String victim : List.of(removedSeen, removedUnseen)) {
            assertThat(u.client().send("DELETE", "/reports/" + victim, null,
                                    Map.of("If-Match", u.client().get("/reports/" + victim).etag()))
                            .status())
                    .isEqualTo(204);
        }
        Set<String> seen = new LinkedHashSet<>(ids(page1));
        String cursor = page1.path("nextCursor").asString();
        int pages = 1;
        while (cursor != null && pages < 10) {
            JsonNode page = u.client().get(query + "&cursor=" + cursor).data();
            for (String id : ids(page)) {
                assertThat(seen.add(id)).as("duplicate " + id).isTrue();
            }
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asString();
            pages++;
        }
        List<String> expected = new ArrayList<>(all);
        expected.remove(removedUnseen);
        // 처음 본 쪽에 있던 것은 이미 봤으므로 남고, 새로 생긴 것은 맨 앞이라 다음 쪽들에 끼어들지 않는다.
        assertThat(seen).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(seen).doesNotContain(added);
        assertThat(ids(u.client().get(query).data()).get(0)).isEqualTo(added);
    }

    @Test
    void at77_storageFailuresNeverLeaveARevisionWithoutItsFile() {
        User u = user();
        String report = createOk(u.client(), u.portfolioId());
        ApiClient.Response saved = saveDraft(u.client(), report, "분석", "## 요약\n본문");
        String key = LedgerFixture.key();
        storage.failNextPuts(1);

        ApiClient.Response failed = publish(u.client(), report, saved.etag(), key);

        // 업로드 실패 → 503, 리비전 없음, 초안은 그대로.
        assertThat(failed.status()).isEqualTo(503);
        assertThat(failed.errorCode()).isEqualTo("REPORT_STORAGE_UNAVAILABLE");
        assertThat(u.client().get("/reports/" + report + "/revisions").data().path("items")).isEmpty();
        assertThat(u.client().get("/reports/" + report + "/draft").data().path("reportTitle").asString())
                .isEqualTo("분석");
        // 같은 멱등키로 다시 시도하면 성공하고, 한 번 더 보내도 리비전이 늘지 않는다.
        ApiClient.Response retried = publish(u.client(), report, saved.etag(), key);
        assertThat(retried.status()).as(retried.body().toString()).isEqualTo(201);
        assertThat(publish(u.client(), report, saved.etag(), key).data().path("revisionNumber").asInt()).isEqualTo(1);
        assertThat(u.client().get("/reports/" + report + "/revisions").data().path("items")).hasSize(1);

        String objectKey = jdbc.sql("""
                        SELECT v.body_object_key FROM portfolio_report_revision v WHERE v.report_id = ?
                        """)
                .param(UuidV7.toBytes(UUID.fromString(report)))
                .query(String.class)
                .single();
        // 키에는 사용자·포트폴리오·리포트 정보가 없다.
        assertThat(objectKey).matches("reports/v1/report/[0-9a-f-]{36}\\.md");
        assertThat(objectKey).doesNotContain(report).doesNotContain(u.portfolioId())
                .doesNotContain(userId(u.email()).toString());
        assertThat(new String(storage.get(objectKey), StandardCharsets.UTF_8)).isEqualTo("## 요약\n본문");
        // 같은 키를 덮어쓸 수 없다.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> storage.put(objectKey, "다른 내용".getBytes(StandardCharsets.UTF_8), "00"))
                .isInstanceOf(com.kharmine.common.application.report.ReportBodyStore.ObjectAlreadyExistsException.class);

        // 목록·초안·태그 조회는 저장소를 읽지 않는다.
        int before = storage.gets.get();
        u.client().get("/reports");
        u.client().get("/portfolios/" + u.portfolioId() + "/reports");
        u.client().get("/reports/" + report + "/draft");
        u.client().get("/reports/" + report + "/revisions");
        u.client().get("/report-tags");
        assertThat(storage.gets.get()).isEqualTo(before);

        // 저장소 장애: 열람은 503, 초안은 남아 있고 다른 기능은 동작한다.
        storage.setUnavailable(true);
        assertThat(u.client().get("/reports/" + report).status()).isEqualTo(503);
        assertThat(u.client().get("/reports/" + report + "/draft").status()).isEqualTo(200);
        assertThat(saveDraft(u.client(), report, "분석 고침", "초안은 저장된다").status()).isEqualTo(200);
        assertThat(u.client().get("/reports").status()).isEqualTo(200);
        storage.setUnavailable(false);

        // 해시 불일치 → 500, 본문 미표시.
        storage.tamper(objectKey, "바뀐 본문".getBytes(StandardCharsets.UTF_8));
        ApiClient.Response tampered = u.client().get("/reports/" + report);
        assertThat(tampered.status()).isEqualTo(500);
        assertThat(tampered.errorCode()).isEqualTo("REPORT_INTEGRITY_FAILED");
        assertThat(tampered.body().toString()).doesNotContain("바뀐 본문");

        // DB 커밋 실패(업로드는 됐지만 리비전이 생기지 않음): 파일은 PENDING으로 남고 정리 작업이 지운다.
        UUID owner = userId(u.email());
        Reserved orphan = objects.reserve(owner, "report", "연결되지 않은 본문");
        objects.upload(orphan);
        Reserved fresh = objects.reserve(owner, "report", "방금 올린 본문");
        objects.upload(fresh);
        assertThat(storage.exists(orphan.objectKey())).isTrue();
        clock.advance(Duration.ofHours(23));
        // 24시간이 안 된 업로드는 건드리지 않는다(발행이 진행 중일 수 있다).
        objects.collectGarbage(1_000);
        assertThat(storage.exists(orphan.objectKey())).isTrue();
        clock.advance(Duration.ofHours(2));
        Reserved recent = objects.reserve(owner, "report", "25시간 뒤에 올린 본문");
        objects.upload(recent);

        GcResult result = objects.collectGarbage(1_000);

        assertThat(result.failed()).isZero();
        assertThat(storage.exists(orphan.objectKey())).isFalse();
        assertThat(storage.exists(fresh.objectKey())).isFalse();
        assertThat(storage.exists(recent.objectKey())).isTrue();
        assertThat(status(orphan.objectKey())).isEqualTo("DELETED");
        assertThat(status(recent.objectKey())).isEqualTo("PENDING");
        // 발행본의 파일은 그대로다.
        assertThat(storage.exists(objectKey)).isTrue();
        assertThat(status(objectKey)).isEqualTo("ATTACHED");
    }

    private String status(String objectKey) {
        return jdbc.sql("SELECT status FROM report_object WHERE object_key = ?")
                .param(objectKey)
                .query(String.class)
                .single();
    }

    @Test
    void at78_deletedReportFilesAreRemovedOnlyAfterThirtyDays() {
        User u = user();
        String kept = createOk(u.client(), u.portfolioId());
        publishOk(u.client(), kept, "남길 리포트", "남는 본문");
        String doomed = createOk(u.client(), u.portfolioId());
        publishOk(u.client(), doomed, "지울 리포트 r1", "본문 1");
        publishOk(u.client(), doomed, "지울 리포트 r2", "본문 2");
        List<String> doomedKeys = jdbc.sql("SELECT body_object_key FROM portfolio_report_revision WHERE report_id = ?")
                .param(UuidV7.toBytes(UUID.fromString(doomed)))
                .query(String.class)
                .list();
        String keptKey = jdbc.sql("SELECT body_object_key FROM portfolio_report_revision WHERE report_id = ?")
                .param(UuidV7.toBytes(UUID.fromString(kept)))
                .query(String.class)
                .single();
        assertThat(doomedKeys).hasSize(2);

        assertThat(u.client().send("DELETE", "/reports/" + doomed, null,
                                Map.of("If-Match", u.client().get("/reports/" + doomed).etag()))
                        .status())
                .isEqualTo(204);

        // 바로 지우지 않는다: DELETE_PENDING, 30일 뒤가 기한이다.
        for (String objectKey : doomedKeys) {
            assertThat(status(objectKey)).isEqualTo("DELETE_PENDING");
            assertThat(storage.exists(objectKey)).isTrue();
        }
        assertThat(jdbc.sql("""
                        SELECT TIMESTAMPDIFF(DAY, MIN(o.created_at), MIN(o.delete_after)) FROM report_object o
                        WHERE o.object_key = ?
                        """)
                        .param(doomedKeys.get(0))
                        .query(Integer.class)
                        .single())
                .isBetween(29, 30);
        assertThat(status(keptKey)).isEqualTo("ATTACHED");

        // 기한 전에는 정리 작업이 남긴다.
        clock.advance(Duration.ofDays(29));
        objects.collectGarbage(1_000);
        for (String objectKey : doomedKeys) {
            assertThat(storage.exists(objectKey)).isTrue();
            assertThat(status(objectKey)).isEqualTo("DELETE_PENDING");
        }

        // 30일이 지나면 파일을 지우고 기록을 DELETED로 바꾼다. 다른 리포트의 파일은 그대로다.
        clock.advance(Duration.ofDays(2));
        storage.setUnavailable(true);
        GcResult whileDown = objects.collectGarbage(1_000);
        // 저장소가 죽어 있으면 기록을 바꾸지 않고 다음 실행에서 다시 시도한다.
        assertThat(whileDown.failed()).isGreaterThanOrEqualTo(2);
        assertThat(status(doomedKeys.get(0))).isEqualTo("DELETE_PENDING");
        storage.setUnavailable(false);
        GcResult result = objects.collectGarbage(1_000);
        assertThat(result.deleted()).isGreaterThanOrEqualTo(2);
        for (String objectKey : doomedKeys) {
            assertThat(storage.exists(objectKey)).isFalse();
            assertThat(status(objectKey)).isEqualTo("DELETED");
        }
        assertThat(storage.exists(keptKey)).isTrue();
        assertThat(status(keptKey)).isEqualTo("ATTACHED");
    }

    // --- 공개 ---

    private static ApiClient.Response patch(ApiClient client, String reportId, Map<String, Object> changes) {
        return client.send(
                "PATCH", "/reports/" + reportId, changes,
                Map.of("If-Match", client.get("/reports/" + reportId).etag()));
    }

    private static void share(ApiClient client, String reportId) {
        ApiClient.Response response = patch(client, reportId, Map.of("visibility", "PUBLIC"));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        assertThat(response.data().path("report").path("visibility").asString()).isEqualTo("PUBLIC");
    }

    /** 다른 테스트가 공개한 리포트와 섞이지 않게 포트폴리오 이름을 고유하게 짓는다. */
    private static String word() {
        return "w" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static List<String> sharedTags(ApiClient client, String text) {
        List<String> names = new ArrayList<>();
        client.get("/shared-report-tags?q=" + encode(text)).data().path("items")
                .forEach(tag -> names.add(tag.path("name").asString()));
        return names;
    }

    private static List<String> sharedIds(ApiClient client, String query) {
        ApiClient.Response response = client.get("/shared-reports?" + query);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return ids(response.data());
    }

    @Test
    void at98_onlyReportsTheAuthorSharedAreVisibleToOthersAndOnlyWhileShared() {
        User author = user();
        ApiClient reader = loggedIn(verifiedUser());
        String word = word();
        String portfolio = createPortfolio(author.client(), word + " 성장");
        publishPlan(author.client(), portfolio, "비밀 투자 논리", "최초 계획");
        String report = createOk(author.client(), portfolio, "반도체");

        // 발행 전에는 공개할 수 없다.
        assertThat(patch(author.client(), report, Map.of("visibility", "PUBLIC")).status()).isEqualTo(400);
        publishOk(author.client(), report, "첫 리포트", "## 요약\n공개할 본문");

        // 기본은 비공개다.
        assertThat(author.client().get("/reports/" + report).data().path("report").path("visibility").asString())
                .isEqualTo("PRIVATE");
        assertThat(sharedIds(reader, "q=" + word)).isEmpty();
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);
        // 남은 공개 범위를 바꿀 수 없다.
        assertThat(reader.send("PATCH", "/reports/" + report, Map.of("visibility", "PUBLIC"), Map.of("If-Match", "\"v0\""))
                        .status())
                .isEqualTo(404);
        assertThat(browser().get("/shared-reports").status()).isEqualTo(401);

        share(author.client(), report);
        saveDraft(author.client(), report, "아직 발행하지 않은 제목", "발행하지 않은 본문");
        assertThat(sharedIds(reader, "q=" + word)).containsExactly(report);
        ApiClient.Response opened = reader.get("/shared-reports/" + report);
        assertThat(opened.status()).isEqualTo(200);
        assertThat(opened.data().path("bodyMarkdown").asString()).contains("공개할 본문");
        assertThat(opened.data().path("report").path("mine").asBoolean()).isFalse();
        assertThat(author.client().get("/shared-reports/" + report).data().path("report").path("mine").asBoolean())
                .isTrue();
        // 작성자·포트폴리오 ID, 초안, 투자 논리, 계획은 나가지 않는다.
        for (String body : List.of(
                opened.body().toString(), reader.get("/shared-reports?q=" + word).body().toString())) {
            assertThat(body).doesNotContain(
                    author.email(), userId(author.email()).toString(), portfolio, "발행하지 않은", "비밀 투자 논리",
                    "portfolioId", "planVersion", "hasUnpublishedDraft", "tagId", "Weight", "quantity", "valueKrw");
        }
        // 소유자용 경로는 공개한 뒤에도 남에게 열리지 않는다.
        assertThat(reader.get("/reports/" + report).status()).isEqualTo(404);
        assertThat(reader.get("/reports/" + report + "/draft").status()).isEqualTo(404);
        assertThat(reader.get("/portfolios/" + portfolio).status()).isEqualTo(404);

        // 차단하면 목록과 직접 주소 모두에서 사라지고, 풀면 다시 보인다.
        String profile = opened.data().path("report").path("author").path("publicProfileId").asString();
        assertThat(reader.send("PUT", "/me/blocks/" + profile, null, Map.of()).status()).isEqualTo(204);
        assertThat(sharedIds(reader, "q=" + word)).isEmpty();
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);
        assertThat(reader.send("DELETE", "/me/blocks/" + profile, null, Map.of()).status()).isEqualTo(204);
        assertThat(sharedIds(reader, "q=" + word)).containsExactly(report);

        // 비공개로 돌리면 바로 안 보인다.
        assertThat(patch(author.client(), report, Map.of("visibility", "PRIVATE")).status()).isEqualTo(200);
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);

        // 보관하면 비공개가 되고, 보관을 풀어도 저절로 공개되지 않는다.
        share(author.client(), report);
        assertThat(patch(author.client(), report, Map.of("status", "ARCHIVED")).status()).isEqualTo(200);
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);
        assertThat(patch(author.client(), report, Map.of("visibility", "PUBLIC")).status()).isEqualTo(400);
        assertThat(patch(author.client(), report, Map.of("status", "ACTIVE")).status()).isEqualTo(200);
        assertThat(sharedIds(reader, "q=" + word)).isEmpty();

        // 커뮤니티 제한 중에는 공개도, 공개 중인 리포트의 새 발행도 안 된다. 비공개로 돌리는 것은 된다.
        share(author.client(), report);
        restrict(author.email(), "DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 7 DAY)");
        ApiClient.Response draft = author.client().get("/reports/" + report + "/draft");
        ApiClient.Response refused = publish(author.client(), report, draft.etag(), LedgerFixture.key());
        assertThat(refused.status()).as(refused.body().toString()).isEqualTo(403);
        assertThat(refused.body().path("error").path("details").path("reason").asString())
                .isEqualTo("COMMUNITY_RESTRICTED");
        assertThat(patch(author.client(), report, Map.of("tags", List.of("새 태그"))).status()).isEqualTo(403);
        assertThat(patch(author.client(), report, Map.of("visibility", "PRIVATE")).status()).isEqualTo(200);
        assertThat(patch(author.client(), report, Map.of("visibility", "PUBLIC")).status()).isEqualTo(403);
        restrict(author.email(), "NULL");

        // AT-100 운영자가 숨기면 남에게 안 보이고, 작성자는 읽을 수 있지만 다시 공개하지 못한다.
        share(author.client(), report);
        operatorHidden(report, true);
        assertThat(sharedIds(reader, "q=" + word)).isEmpty();
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);
        ApiClient.Response own = author.client().get("/reports/" + report);
        assertThat(own.status()).isEqualTo(200);
        assertThat(own.data().path("report").path("hiddenByOperator").asBoolean()).isTrue();
        assertThat(patch(author.client(), report, Map.of("visibility", "PRIVATE")).status()).isEqualTo(200);
        ApiClient.Response again = patch(author.client(), report, Map.of("visibility", "PUBLIC"));
        assertThat(again.status()).isEqualTo(403);
        assertThat(again.body().path("error").path("details").path("reason").asString()).isEqualTo("CONTENT_HIDDEN");
        operatorHidden(report, false);

        // 작성자 계정이 정지되거나 포트폴리오를 보관하면 안 보인다.
        share(author.client(), report);
        accountStatus(author.email(), "SUSPENDED");
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);
        accountStatus(author.email(), "ACTIVE");
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(200);
        jdbc.sql("UPDATE portfolio SET status = 'ARCHIVED' WHERE id = ?")
                .param(UuidV7.toBytes(UUID.fromString(portfolio)))
                .update();
        assertThat(sharedIds(reader, "q=" + word)).isEmpty();
        assertThat(reader.get("/shared-reports/" + report).status()).isEqualTo(404);
    }

    private void operatorHidden(String reportId, boolean hidden) {
        jdbc.sql("UPDATE portfolio_report SET hidden_by_operator = ? WHERE id = ?")
                .params(hidden, UuidV7.toBytes(UUID.fromString(reportId)))
                .update();
    }

    private void restrict(String email, String until) {
        jdbc.sql("UPDATE app_user SET community_restricted_until = " + until + " WHERE email = ?").param(email).update();
    }

    private void accountStatus(String email, String status) {
        jdbc.sql("UPDATE app_user SET account_status = ? WHERE email = ?").params(status, email).update();
    }

    @Test
    void at99_sharedReportsAreSearchedByStockTagAndTitleWithStablePages() {
        User one = user();
        User two = user();
        String word = word();
        String growth = createPortfolio(one.client(), word + " Growth_100%");
        String income = createPortfolio(two.client(), word + " 배당");

        ApiClient.Response created = one.client().send(
                "POST", "/portfolios/" + growth + "/reports",
                Map.of("template", "BLANK", "tags", List.of("AI 반도체"), "instrumentIds", List.of(LedgerFixture.X)),
                Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        String withStock = created.data().path("report").path("reportId").asString();
        String tagged = createOk(two.client(), income, "ai 전망", "배당");
        String plain = createOk(two.client(), income);
        publishOk(one.client(), withStock, "가 리포트", "본문");
        clock.advance(Duration.ofMinutes(1));
        publishOk(two.client(), tagged, "나 리포트", "본문");
        clock.advance(Duration.ofMinutes(1));
        publishOk(two.client(), plain, "다 리포트", "본문");
        share(one.client(), withStock);
        share(two.client(), tagged);
        share(two.client(), plain);

        ApiClient reader = one.client();
        String q = "q=" + word;
        // 내가 공개한 것과 남이 공개한 것이 함께, 최근 발행순으로 나온다.
        assertThat(sharedIds(reader, q)).containsExactly(plain, tagged, withStock);
        assertThat(sharedIds(reader, q + "&sort=title")).containsExactly(withStock, tagged, plain);
        // 종목·태그(일부만 적어도, 대소문자·# 상관없이)·포트폴리오 이름.
        assertThat(sharedIds(reader, q + "&instrumentId=" + LedgerFixture.X)).containsExactly(withStock);
        assertThat(sharedIds(reader, q + "&tag=" + encode("#Ai"))).containsExactly(tagged, withStock);
        assertThat(sharedIds(reader, q + "&tag=" + encode("배당"))).containsExactly(tagged);
        assertThat(sharedIds(reader, "q=" + encode(word + " growth"))).containsExactly(withStock);
        // 자동 완성에는 공개한 리포트의 태그만 나온다(같은 태그는 묶어서 센다).
        assertThat(sharedTags(reader, word)).isEmpty();
        assertThat(sharedTags(reader, "#Ai")).anyMatch(tag -> tag.toLowerCase().startsWith("ai"));
        assertThat(patch(two.client(), createOk(two.client(), income), Map.of("tags", List.of(word + "비공개"))).status())
                .isEqualTo(200);
        assertThat(sharedTags(reader, word)).isEmpty();
        assertThat(browser().get("/shared-report-tags").status()).isEqualTo(401);
        // LIKE 특수문자는 글자 그대로다.
        assertThat(sharedIds(reader, "q=" + encode(word + " Growth_100%"))).containsExactly(withStock);
        assertThat(sharedIds(reader, "q=" + encode(word + "%"))).isEmpty();

        // 쪽 이동: 겹치거나 빠지지 않고, 다른 조건에는 cursor를 못 쓴다.
        for (int i = 0; i < 9; i++) {
            String more = createOk(two.client(), income);
            publishOk(two.client(), more, "추가 " + i, "본문");
            share(two.client(), more);
        }
        ApiClient.Response first = reader.get("/shared-reports?limit=10&" + q);
        String next = first.data().path("nextCursor").asString();
        assertThat(first.data().path("prevCursor").isNull()).isTrue();
        ApiClient.Response second = reader.get("/shared-reports?limit=10&" + q + "&cursor=" + next);
        List<String> all = new ArrayList<>(ids(first.data()));
        all.addAll(ids(second.data()));
        assertThat(all).hasSize(12).doesNotHaveDuplicates();
        assertThat(second.data().path("nextCursor").isNull()).isTrue();
        String back = second.data().path("prevCursor").asString();
        assertThat(ids(reader.get("/shared-reports?limit=10&" + q + "&cursor=" + back).data())).isEqualTo(ids(first.data()));
        assertThat(reader.get("/shared-reports?limit=10&q=other&cursor=" + next).status()).isEqualTo(400);
        assertThat(reader.get("/shared-reports?sort=-updatedAt").status()).isEqualTo(400);
        assertThat(reader.get("/shared-reports?q=" + "x".repeat(121)).status()).isEqualTo(400);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
