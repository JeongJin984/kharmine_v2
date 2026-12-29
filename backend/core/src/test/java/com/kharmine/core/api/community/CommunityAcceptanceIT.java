package com.kharmine.core.api.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.community.BadgeService.Subject;
import com.kharmine.common.application.community.CommunityRateLimiter;
import com.kharmine.common.application.community.CommunityService;
import com.kharmine.common.application.community.CommunityService.Viewer;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import com.kharmine.core.support.TestWorker;
import java.time.Duration;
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
import tools.jackson.databind.JsonNode;

/**
 * M4 커뮤니티·라벨 인수 테스트 (TEST 4장): AT-46 본인만 수정·삭제, AT-47 커뮤니티 제한,
 * AT-48 동의 OFF·철회·만료 숨김, AT-49 라벨 문구·데모 표시, AT-50 미배정 현금 분모 포함, AT-51 민감 정보 없음.
 */
class CommunityAcceptanceIT extends ApiIntegrationTest {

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
    CommunityService community;

    @Autowired
    CommunityRateLimiter limiter;

    TestWorker worker;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("DELETE FROM price_fetch_inflight").update();
        jdbc.sql("DELETE FROM price_current").update();
        jdbc.sql("DELETE FROM fx_current").update();
        limiter.reset();
        worker = new TestWorker(queue, marketData, ids, clock, evaluator, recalculations, badges);
    }

    // --- 도우미 ---

    private record Member(ApiClient client, String email) {
    }

    private Member member() {
        String email = verifiedUser();
        return new Member(loggedIn(email), email);
    }

    private UUID userId(String email) {
        return UuidV7.fromBytes(
                jdbc.sql("SELECT id FROM app_user WHERE email = ?").param(email).query(byte[].class).single());
    }

    private String profileId(String email) {
        return UuidV7.fromBytes(jdbc.sql("SELECT p.id FROM public_profile p JOIN app_user u ON u.id = p.user_id WHERE u.email = ?")
                        .param(email)
                        .query(byte[].class)
                        .single())
                .toString();
    }

    private static ApiClient.Response createPost(ApiClient client, String tag, UUID instrument, String title, String body) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("tags", List.of(tag));
        if (instrument != null) {
            request.put("instrumentId", instrument.toString());
        }
        request.put("title", title);
        request.put("bodyMarkdown", body);
        return client.send("POST", "/posts", request, Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static String postOk(ApiClient client, String tag, UUID instrument, String title) {
        ApiClient.Response response = createPost(client, tag, instrument, title, "본문 " + title);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("postId").asString();
    }

    private static ApiClient.Response comment(ApiClient client, String postId, String parent, String body) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("bodyMarkdown", body);
        if (parent != null) {
            request.put("parentCommentId", parent);
        }
        return client.send("POST", "/posts/" + postId + "/comments", request, Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static String commentOk(ApiClient client, String postId, String parent, String body) {
        ApiClient.Response response = comment(client, postId, parent, body);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("commentId").asString();
    }

    private static ApiClient.Response setBadges(ApiClient client, boolean enabled, List<String> hidden) {
        return client.send(
                "PUT", "/me/badge-preferences", Map.of("enabled", enabled, "hiddenInstrumentIds", hidden),
                Map.of("If-Match", client.get("/me/badge-preferences").etag()));
    }

    private static List<String> badgeCodes(JsonNode node) {
        List<String> codes = new ArrayList<>();
        node.path("badges").forEach(badge -> codes.add(badge.path("code").asString()));
        return codes;
    }

    /** 계좌 하나에 현금과 X를 넣는다. X는 50,000원이다. */
    private String ledger(ApiClient client, String cash, String xQuantity) {
        String account = LedgerFixture.createAccount(client, "계좌");
        LedgerFixture.recordOk(client, LedgerFixture.cashIn(account, cash));
        LedgerFixture.recordOk(client, LedgerFixture.buy(account, LedgerFixture.X, xQuantity, "50000"));
        return account;
    }

    private void refreshPrices(ApiClient client) {
        assertThat(client.post("/market-data/refreshes", Map.of("scope", "ASSETS", "trigger", "PAGE_OPEN")).status())
                .isEqualTo(202);
        worker.drain();
    }

    // --- 테스트 ---

    @Test
    void at46_onlyTheAuthorCanEditOrDelete() {
        Member author = member();
        Member other = member();
        String post = postOk(author.client(), "자유", null, "처음 쓴 제목");
        String reply = commentOk(other.client(), post, null, "남이 쓴 댓글");
        String etag = author.client().get("/posts/" + post).etag();

        // 남의 글·댓글은 고치거나 지울 수 없다.
        ApiClient.Response edit = other.client().send(
                "PATCH", "/posts/" + post, Map.of("title", "가로챈 제목"), Map.of("If-Match", etag));
        assertThat(edit.status()).isEqualTo(403);
        assertThat(edit.errorCode()).isEqualTo("FORBIDDEN");
        assertThat(other.client().send("DELETE", "/posts/" + post, null, Map.of()).status()).isEqualTo(403);
        assertThat(author.client().send("PATCH", "/comments/" + reply, Map.of("bodyMarkdown", "바꿈"),
                                Map.of("If-Match", "\"v0\""))
                        .status())
                .isEqualTo(403);
        assertThat(author.client().send("DELETE", "/comments/" + reply, null, Map.of()).status()).isEqualTo(403);
        assertThat(author.client().get("/posts/" + post).data().path("title").asString()).isEqualTo("처음 쓴 제목");

        // 본인은 고칠 수 있고 수정 시각이 표시된다. 버전 없이는 428, 예전 버전으로는 412.
        assertThat(author.client().get("/posts/" + post).data().path("editedAt").isNull()).isTrue();
        assertThat(author.client().send("PATCH", "/posts/" + post, Map.of("title", "x"), Map.of()).status())
                .isEqualTo(428);
        ApiClient.Response edited = author.client().send(
                "PATCH", "/posts/" + post, Map.of("title", "고친 제목", "bodyMarkdown", "고친 본문"),
                Map.of("If-Match", etag));
        assertThat(edited.status()).as(edited.body().toString()).isEqualTo(200);
        assertThat(edited.data().path("title").asString()).isEqualTo("고친 제목");
        assertThat(edited.data().path("editedAt").isNull()).isFalse();
        assertThat(edited.data().path("mine").asBoolean()).isTrue();
        assertThat(other.client().get("/posts/" + post).data().path("mine").asBoolean()).isFalse();
        assertThat(author.client().send("PATCH", "/posts/" + post, Map.of("title", "또"), Map.of("If-Match", etag))
                        .status())
                .isEqualTo(412);
        ApiClient.Response commentEdit = other.client().send(
                "PATCH", "/comments/" + reply, Map.of("bodyMarkdown", "고친 댓글"), Map.of("If-Match", "\"v0\""));
        assertThat(commentEdit.status()).isEqualTo(200);
        assertThat(commentEdit.data().path("bodyMarkdown").asString()).isEqualTo("고친 댓글");
        assertThat(commentEdit.data().path("editedAt").isNull()).isFalse();

        // 대댓글은 1단계까지.
        // 테스트 시계는 멈춰 있다. 작성 순서가 드러나도록 조금 흘려보낸다.
        clock.advance(Duration.ofMillis(10));
        String child = commentOk(author.client(), post, reply, "답글");
        ApiClient.Response grandchild = comment(other.client(), post, child, "답글의 답글");
        assertThat(grandchild.status()).isEqualTo(400);
        assertThat(comment(other.client(), post, UUID.randomUUID().toString(), "없는 부모").status()).isEqualTo(400);

        // 댓글을 지우면 자리만 남고 본문·작성자는 나가지 않는다.
        assertThat(other.client().send("DELETE", "/comments/" + reply, null, Map.of()).status()).isEqualTo(204);
        JsonNode comments = author.client().get("/posts/" + post + "/comments").data().path("items");
        assertThat(comments).hasSize(2);
        assertThat(comments.get(0).path("status").asString()).isEqualTo("DELETED");
        assertThat(comments.get(0).path("bodyMarkdown").isNull()).isTrue();
        assertThat(comments.get(0).path("author").isNull()).isTrue();
        assertThat(comments.get(1).path("parentCommentId").asString()).isEqualTo(reply);
        assertThat(author.client().get("/posts/" + post + "/comments").body().toString()).doesNotContain("고친 댓글");

        // 글을 지우면 누구에게도 없다. 댓글 API에도 부모 글의 접근 범위가 적용된다.
        assertThat(author.client().send("DELETE", "/posts/" + post, null, Map.of()).status()).isEqualTo(204);
        for (ApiClient client : List.of(author.client(), other.client())) {
            assertThat(client.get("/posts/" + post).status()).isEqualTo(404);
            assertThat(client.get("/posts/" + post + "/comments").status()).isEqualTo(404);
        }
        assertThat(comment(other.client(), post, null, "지운 글에 댓글").status()).isEqualTo(404);
        assertThat(author.client().send("DELETE", "/posts/" + post, null, Map.of()).status()).isEqualTo(404);
        // 로그인하지 않으면 읽을 수 없다.
        assertThat(browser().get("/posts").status()).isEqualTo(401);
    }

    @Test
    void at47_communityRestrictionBlocksWritingButNotDeleteReportOrBlock() {
        Member restricted = member();
        Member other = member();
        String own = postOk(restricted.client(), "자유", null, "제한 전에 쓴 글");
        String ownComment = commentOk(restricted.client(), own, null, "제한 전에 쓴 댓글");
        String others = postOk(other.client(), "자유", null, "남의 글");
        jdbc.sql("UPDATE app_user SET community_restricted_until = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 7 DAY) WHERE email = ?")
                .param(restricted.email())
                .update();

        // 글·댓글 쓰기와 수정이 막힌다.
        List<ApiClient.Response> writes = List.of(
                createPost(restricted.client(), "자유", null, "제한 중 글", "본문"),
                comment(restricted.client(), others, null, "제한 중 댓글"),
                restricted.client().send("PATCH", "/posts/" + own, Map.of("title", "수정"),
                        Map.of("If-Match", restricted.client().get("/posts/" + own).etag())),
                restricted.client().send("PATCH", "/comments/" + ownComment, Map.of("bodyMarkdown", "수정"),
                        Map.of("If-Match", "\"v0\"")));
        for (ApiClient.Response write : writes) {
            assertThat(write.status()).as(write.body().toString()).isEqualTo(403);
            assertThat(write.errorCode()).isEqualTo("FORBIDDEN");
            assertThat(write.body().path("error").path("details").path("reason").asString())
                    .isEqualTo("COMMUNITY_RESTRICTED");
            assertThat(write.body().path("error").path("details").has("until")).isTrue();
        }
        // 읽기·자산 기능은 그대로다.
        assertThat(restricted.client().get("/posts").status()).isEqualTo(200);
        assertThat(restricted.client().get("/posts/" + others).status()).isEqualTo(200);
        assertThat(restricted.client().get("/assets").status()).isEqualTo(200);
        assertThat(restricted.client().get("/me").data().path("communityRestrictedUntil").isNull()).isFalse();
        // 삭제·신고·차단은 된다.
        assertThat(restricted.client().send("POST", "/community-reports",
                                Map.of("targetType", "POST", "targetId", others, "reasonCode", "SPAM"),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(201);
        assertThat(restricted.client().send("PUT", "/me/blocks/" + profileId(other.email()), null, Map.of()).status())
                .isEqualTo(204);
        assertThat(restricted.client().send("DELETE", "/comments/" + ownComment, null, Map.of()).status())
                .isEqualTo(204);
        assertThat(restricted.client().send("DELETE", "/posts/" + own, null, Map.of()).status()).isEqualTo(204);

        // 기한이 지나면 다시 쓸 수 있다.
        jdbc.sql("UPDATE app_user SET community_restricted_until = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 MINUTE) WHERE email = ?")
                .param(restricted.email())
                .update();
        assertThat(createPost(restricted.client(), "자유", null, "풀린 뒤 글", "본문").status()).isEqualTo(201);
    }

    @Test
    void at48_labelsNeedConsentAndVanishOnWithdrawalHidingExpiryOrLedgerChange() {
        Member holder = member();
        Member reader = member();
        String account = ledger(holder.client(), "10000000", "90");
        refreshPrices(holder.client());
        String post = postOk(holder.client(), "종목", LedgerFixture.X, "X 이야기");
        // 태그가 "종목"이어도 종목을 달지 않은 글에는 라벨이 없다.
        String general = postOk(holder.client(), "종목", null, "종목 없는 글");
        String reply = commentOk(holder.client(), post, null, "작성자 댓글");
        UUID holderId = userId(holder.email());
        Subject subject = new Subject(holderId, LedgerFixture.X);

        // 기본은 꺼짐: 라벨이 전혀 없다.
        assertThat(holder.client().get("/me/badge-preferences").data().path("enabled").asBoolean()).isFalse();
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM badge_snapshot WHERE user_id = ?")
                        .param(UuidV7.toBytes(holderId))
                        .query(Integer.class)
                        .single())
                .isZero();

        // 켜면 종목을 단 글과 그 댓글에만, 그 종목에 대해서만 붙는다.
        ApiClient.Response enabled = setBadges(holder.client(), true, List.of());
        assertThat(enabled.status()).as(enabled.body().toString()).isEqualTo(200);
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data()))
                .containsExactly("HIGH_WEIGHT_DECLARED", "HOLDING_DECLARED");
        assertThat(badgeCodes(reader.client().get("/posts/" + post + "/comments").data().path("items").get(0)))
                .containsExactly("HIGH_WEIGHT_DECLARED", "HOLDING_DECLARED");
        assertThat(badgeCodes(reader.client().get("/posts/" + general).data())).isEmpty();
        JsonNode feed = reader.client().get("/posts?instrumentId=" + LedgerFixture.X).data();
        assertThat(badgeCodes(feed.path("items").get(0))).hasSize(2);
        // 다른 종목 글에는 그 종목 라벨만(없으면 없음).
        String otherInstrument = postOk(holder.client(), "종목", LedgerFixture.Y, "Y 이야기");
        assertThat(badgeCodes(reader.client().get("/posts/" + otherInstrument).data())).isEmpty();

        // 종목별 숨김.
        assertThat(setBadges(holder.client(), true, List.of(LedgerFixture.X.toString())).status()).isEqualTo(200);
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        assertThat(setBadges(holder.client(), true, List.of()).status()).isEqualTo(200);
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).hasSize(2);

        // 원장이 바뀌면 다시 계산될 때까지 이전 라벨은 나가지 않는다.
        LedgerFixture.recordOk(holder.client(), LedgerFixture.sell(account, LedgerFixture.X, "90", "50000"));
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        worker.drain();
        // 전부 팔았으니 다시 계산해도 라벨이 없다.
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        limiter.reset();
        LedgerFixture.recordOk(holder.client(), LedgerFixture.buy(account, LedgerFixture.X, "90", "50000"));
        worker.drain();
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).hasSize(2);

        // 계정이 정지되면 즉시 숨긴다.
        jdbc.sql("UPDATE app_user SET account_status = 'SUSPENDED' WHERE id = ?").param(UuidV7.toBytes(holderId)).update();
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        jdbc.sql("UPDATE app_user SET account_status = 'ACTIVE' WHERE id = ?").param(UuidV7.toBytes(holderId)).update();
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).hasSize(2);

        // 계좌를 보관하면(보유 범위에서 빠지면) 즉시 숨기고, 다시 계산해도 없다.
        ApiClient.Response archived = holder.client().send(
                "PATCH", "/accounts/" + account, Map.of("status", "ARCHIVED"),
                Map.of("If-Match", holder.client().get("/accounts/" + account).etag()));
        assertThat(archived.status()).isEqualTo(200);
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        worker.drain();
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        assertThat(holder.client().send("PATCH", "/accounts/" + account, Map.of("status", "ACTIVE"),
                                Map.of("If-Match", archived.etag()))
                        .status())
                .isEqualTo(200);
        worker.drain();
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).hasSize(2);

        // 철회: 끄는 즉시 사라지고 계산 결과도 지운다. 예전 버전으로는 바꿀 수 없다.
        String staleEtag = holder.client().get("/me/badge-preferences").etag();
        assertThat(setBadges(holder.client(), false, List.of()).status()).isEqualTo(200);
        assertThat(badgeCodes(reader.client().get("/posts/" + post).data())).isEmpty();
        assertThat(badgeCodes(reader.client().get("/posts/" + post + "/comments").data().path("items").get(0))).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM badge_snapshot WHERE user_id = ?")
                        .param(UuidV7.toBytes(holderId))
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(holder.client().send("PUT", "/me/badge-preferences", Map.of("enabled", true),
                                Map.of("If-Match", staleEtag))
                        .status())
                .isEqualTo(412);
        assertThat(holder.client().send("PUT", "/me/badge-preferences", Map.of("enabled", true), Map.of()).status())
                .isEqualTo(428);
        assertThat(reply).isNotBlank();

        // 만료: 계산한 지 36시간이 지나면 다시 계산되기 전에는 보여 주지 않는다.
        assertThat(setBadges(holder.client(), true, List.of()).status()).isEqualTo(200);
        assertThat(badges.visibleBadges(List.of(subject)).get(subject)).hasSize(2);
        clock.advance(Duration.ofHours(35));
        assertThat(badges.visibleBadges(List.of(subject)).get(subject)).hasSize(2);
        clock.advance(Duration.ofHours(2));
        assertThat(badges.visibleBadges(List.of(subject))).isEmpty();
    }

    @Test
    void at49_labelWordingAlwaysSaysSelfDeclaredAndMockPricesAreMarkedDemo() {
        Member holder = member();
        Member reader = member();
        ledger(holder.client(), "10000000", "90");
        refreshPrices(holder.client());
        assertThat(setBadges(holder.client(), true, List.of()).status()).isEqualTo(200);
        String post = postOk(holder.client(), "종목", LedgerFixture.X, "X 이야기");

        JsonNode view = reader.client().get("/posts/" + post).data();

        assertThat(view.path("badges")).hasSize(2);
        for (JsonNode badge : view.path("badges")) {
            assertThat(badge.path("text").asString()).contains("본인 입력");
            assertThat(badge.path("tooltip").asString()).isEqualTo("본인 입력 기준, 확인되지 않음");
            assertThat(badge.path("calculatedAt").isNull()).isFalse();
            assertThat(badge.toString()).doesNotContain("인증", "대주주", "검증");
            // 라벨에는 비중·금액·수량이 없다.
            List<String> fields = new ArrayList<>();
            badge.propertyNames().forEach(fields::add);
            assertThat(fields).containsExactlyInAnyOrder("code", "text", "tooltip", "calculatedAt", "demo");
        }
        Map<String, JsonNode> byCode = new LinkedHashMap<>();
        view.path("badges").forEach(badge -> byCode.put(badge.path("code").asString(), badge));
        assertThat(byCode.get("HIGH_WEIGHT_DECLARED").path("text").asString()).isEqualTo("고비중(본인 입력 기준)");
        // 모의 시세로 계산한 고비중에는 데모 표시.
        assertThat(byCode.get("HIGH_WEIGHT_DECLARED").path("demo").asBoolean()).isTrue();
        assertThat(byCode.get("HOLDING_DECLARED").path("text").asString()).isEqualTo("보유 중(본인 입력)");
        assertThat(byCode.get("HOLDING_DECLARED").path("demo").asBoolean()).isFalse();
    }

    @Test
    void at50_unallocatedCashCountsInTheHighWeightDenominator() {
        // X 1,500,000 + 현금 8,500,000(어느 포트폴리오에도 배정하지 않음) → 15%. 현금을 빼면 100%가 되지만 라벨은 없어야 한다.
        Member low = member();
        ledger(low.client(), "10000000", "30");
        // X 2,000,000 / 10,000,000 = 정확히 20% → 고비중.
        Member boundary = member();
        ledger(boundary.client(), "10000000", "40");
        // 가격을 받기 전: 전체 범위가 COMPLETE가 아니므로 고비중은 보류하고 보유 중만 낸다.
        Member reader = member();
        assertThat(setBadges(low.client(), true, List.of()).status()).isEqualTo(200);
        String earlyPost = postOk(low.client(), "종목", LedgerFixture.X, "가격 받기 전");
        assertThat(badgeCodes(reader.client().get("/posts/" + earlyPost).data())).containsExactly("HOLDING_DECLARED");

        assertThat(setBadges(boundary.client(), true, List.of()).status()).isEqualTo(200);
        refreshPrices(low.client());
        refreshPrices(boundary.client());
        String lowPost = postOk(low.client(), "종목", LedgerFixture.X, "15%");
        String boundaryPost = postOk(boundary.client(), "종목", LedgerFixture.X, "20%");

        assertThat(badgeCodes(reader.client().get("/posts/" + lowPost).data())).containsExactly("HOLDING_DECLARED");
        assertThat(badgeCodes(reader.client().get("/posts/" + boundaryPost).data()))
                .containsExactly("HIGH_WEIGHT_DECLARED", "HOLDING_DECLARED");
        // 자산 화면의 전체 합계(미배정 포함)가 분모다.
        assertThat(low.client().get("/assets").data().path("unfilteredSummary").path("totalValueKrw").asString())
                .startsWith("10000000");
    }

    @Test
    void at51_responsesCarryNoIdentityOrFinancialDetails() {
        Member holder = member();
        Member reader = member();
        String account = ledger(holder.client(), "10000000", "90");
        refreshPrices(holder.client());
        assertThat(setBadges(holder.client(), true, List.of()).status()).isEqualTo(200);
        String post = postOk(holder.client(), "종목", LedgerFixture.X, "X 이야기");
        commentOk(holder.client(), post, null, "작성자 댓글");
        commentOk(reader.client(), post, null, "읽는 사람 댓글");
        assertThat(reader.client().send("PUT", "/me/blocks/" + profileId(holder.email()), null, Map.of()).status())
                .isEqualTo(204);
        String blocks = reader.client().get("/me/blocks").body().toString();
        assertThat(reader.client().send("DELETE", "/me/blocks/" + profileId(holder.email()), null, Map.of()).status())
                .isEqualTo(204);

        UUID holderId = userId(holder.email());
        List<String> responses = List.of(
                reader.client().get("/posts").body().toString(),
                reader.client().get("/posts/" + post).body().toString(),
                reader.client().get("/posts/" + post + "/comments").body().toString(),
                blocks);
        for (String response : responses) {
            // 로그인 ID·이메일·내부 사용자 ID·계좌가 없다.
            assertThat(response).doesNotContain(holder.email(), holderId.toString(), account);
            assertThat(response).doesNotContain(
                    "authorUserId", "userId", "email", "accountId", "accountName", "reporterUserId");
            // 금액·수량·비중이 없다.
            assertThat(response).doesNotContain(
                    "quantity", "valueKrw", "totalValueKrw", "weight", "Weight", "averageCost", "price\"");
            assertThat(response).doesNotContain("4500000", "10000000", "\"90\"");
        }
        // 작성자는 공개 프로필 ID와 닉네임으로만 드러난다.
        JsonNode author = reader.client().get("/posts/" + post).data().path("author");
        assertThat(author.path("publicProfileId").asString()).isEqualTo(profileId(holder.email()));
        assertThat(author.path("publicProfileId").asString()).isNotEqualTo(holderId.toString());
        List<String> fields = new ArrayList<>();
        author.propertyNames().forEach(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("publicProfileId", "nickname");
        // 다른 사용자의 보유를 조회하는 경로는 없다.
        assertThat(reader.client().get("/users/" + holderId + "/holdings").status()).isIn(404, 405);
        assertThat(reader.client().get("/users/" + profileId(holder.email()) + "/holdings").status()).isIn(404, 405);
        // 남의 계좌·포트폴리오는 여전히 404.
        assertThat(reader.client().get("/accounts/" + account).status()).isEqualTo(404);
    }

    private static List<String> tagNames(ApiClient client, String query) {
        List<String> names = new ArrayList<>();
        client.get("/post-tags?q=" + query).data().path("items").forEach(tag ->
                names.add(tag.path("name").asString() + ":" + tag.path("postCount").asInt()));
        return names;
    }

    private static ApiClient.Response post(ApiClient client, List<String> tags) {
        return client.send("POST", "/posts", Map.of("tags", tags, "title", "태그 글", "bodyMarkdown", "본문"),
                Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    @Test
    @DisplayName("AT-101 글에 태그를 붙여 찾고, 자동 완성에는 보이는 글의 태그만 나온다")
    void at101_tagsReplaceBoardsAndAutocompleteOnlyShowsVisiblePosts() {
        Member author = member();
        Member other = member();
        Member reader = member();
        String word = "t" + UUID.randomUUID().toString().substring(0, 8);

        // 같은 태그는 하나로, 순서와 처음 쓴 모양을 지킨다.
        ApiClient.Response created = post(author.client(), List.of(word + " 투자", word.toUpperCase() + "  투자", word + "_논리"));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        String first = created.data().path("postId").asString();
        List<String> tags = new ArrayList<>();
        created.data().path("tags").forEach(tag -> tags.add(tag.asString()));
        assertThat(tags).containsExactly(word + " 투자", word + "_논리");
        String second = post(other.client(), List.of(word + " 투자")).data().path("postId").asString();
        // 태그가 없어도 쓸 수 있다.
        assertThat(post(other.client(), List.of()).status()).isEqualTo(201);

        // 일부만 적어도, 대소문자·# 상관없이. 많이 쓰인 순이고 특수문자는 글자 그대로다.
        assertThat(tagNames(reader.client(), word)).containsExactly(word + " 투자:2", word + "_논리:1");
        assertThat(tagNames(reader.client(), "%23" + word.toUpperCase() + "_")).containsExactly(word + "_논리:1");
        assertThat(tagNames(reader.client(), word + "%25")).isEmpty();
        JsonNode found = reader.client().get("/posts?tag=" + word + "_").data().path("items");
        assertThat(found).hasSize(1);
        assertThat(found.get(0).path("postId").asString()).isEqualTo(first);
        assertThat(found.get(0).path("tags")).hasSize(2);
        assertThat(browser().get("/post-tags").status()).isEqualTo(401);

        // 규칙에 안 맞는 태그와 11개는 거부한다.
        assertThat(post(author.client(), List.of("#해시")).status()).isEqualTo(400);
        assertThat(post(author.client(), List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11")).status())
                .isEqualTo(400);
        assertThat(reader.client().get("/post-tags?q=" + "가".repeat(31)).status()).isEqualTo(400);

        // 고치기: 태그를 빼고 보내면 그대로, 보내면 바뀐다.
        ApiClient.Response renamed = author.client().send(
                "PATCH", "/posts/" + first, Map.of("title", "고친 제목"), Map.of("If-Match", created.etag()));
        assertThat(renamed.status()).as(renamed.body().toString()).isEqualTo(200);
        assertThat(renamed.data().path("tags")).hasSize(2);
        ApiClient.Response retagged = author.client().send(
                "PATCH", "/posts/" + first, Map.of("tags", List.of(word + " 새것")), Map.of("If-Match", renamed.etag()));
        assertThat(retagged.data().path("tags")).hasSize(1);
        assertThat(tagNames(reader.client(), word)).containsExactly(word + " 새것:1", word + " 투자:1");

        // 숨긴 글, 차단한 작성자, 지운 글의 태그는 나오지 않는다.
        jdbc.sql("UPDATE community_post SET status = 'HIDDEN' WHERE id = ?")
                .param(UuidV7.toBytes(UUID.fromString(first)))
                .update();
        assertThat(tagNames(reader.client(), word)).containsExactly(word + " 투자:1");
        String profile = profileId(other.email());
        assertThat(reader.client().send("PUT", "/me/blocks/" + profile, null, Map.of()).status()).isEqualTo(204);
        assertThat(tagNames(reader.client(), word)).isEmpty();
        assertThat(reader.client().get("/posts/" + second).data().path("tags")).isEmpty();
        assertThat(other.client().send("DELETE", "/posts/" + second, null, Map.of()).status()).isEqualTo(204);
        assertThat(tagNames(author.client(), word)).isEmpty();
    }

    @Test
    void feedSearchBlocksReportsHiddenPostsAndRateLimit() {
        Member a = member();
        Member b = member();
        String general = postOk(a.client(), "자유", null, "반도체 사이클 이야기");
        clock.advance(Duration.ofSeconds(1));
        String instrument = postOk(a.client(), "종목", LedgerFixture.X, "X 종목 글");
        clock.advance(Duration.ofSeconds(1));
        String thesis = postOk(b.client(), "투자 논리", null, "100%_할인 [특수문자]");

        // 태그·종목·검색 필터. 검색은 글자 그대로(와일드카드가 아니다).
        List<String> generalIds = new ArrayList<>();
        b.client().get("/posts?tag=자유&q=반도체").data().path("items")
                .forEach(item -> generalIds.add(item.path("postId").asString()));
        assertThat(generalIds).contains(general).doesNotContain(instrument, thesis);
        JsonNode wildcard = b.client().get("/posts?q=%25_").data().path("items");
        assertThat(wildcard).hasSize(1);
        assertThat(wildcard.get(0).path("postId").asString()).isEqualTo(thesis);
        // 목록에는 본문이 없다.
        assertThat(wildcard.get(0).path("bodyMarkdown").isNull()).isTrue();
        assertThat(b.client().get("/posts?q=가").status()).isEqualTo(400);
        assertThat(b.client().get("/posts?sort=popular").status()).isEqualTo(400);
        assertThat(createPost(a.client(), "종목", UUID.randomUUID(), "없는 종목", "본문").status()).isEqualTo(400);
        assertThat(createPost(a.client(), "자유", null, "가".repeat(121), "본문").status()).isEqualTo(400);

        // 신고: 같은 신고자·대상·사유의 미처리 신고는 하나뿐이고 기존 것을 돌려준다.
        limiter.reset();
        Map<String, Object> report = Map.of(
                "targetType", "POST", "targetId", general, "reasonCode", "SPAM", "description", "광고입니다");
        ApiClient.Response first = b.client().send("POST", "/community-reports", report, Map.of("Idempotency-Key", LedgerFixture.key()));
        ApiClient.Response again = b.client().send("POST", "/community-reports", report, Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(first.status()).as(first.body().toString()).isEqualTo(201);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.data().path("reportId").asString()).isEqualTo(first.data().path("reportId").asString());
        assertThat(first.data().path("status").asString()).isEqualTo("OPEN");
        // 사유가 다르면 다른 신고다.
        assertThat(b.client().send("POST", "/community-reports",
                                Map.of("targetType", "POST", "targetId", general, "reasonCode", "ABUSE"),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(201);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM community_report WHERE target_id = ?")
                        .param(UuidV7.toBytes(UUID.fromString(general)))
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        // 본인 글·없는 대상·잘못된 사유.
        assertThat(a.client().send("POST", "/community-reports", report, Map.of("Idempotency-Key", LedgerFixture.key())).status())
                .isEqualTo(400);
        assertThat(b.client().send("POST", "/community-reports",
                                Map.of("targetType", "POST", "targetId", UUID.randomUUID().toString(), "reasonCode", "SPAM"),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(404);
        assertThat(b.client().send("POST", "/community-reports",
                                Map.of("targetType", "POST", "targetId", general, "reasonCode", "BORING"),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(400);

        // 차단: 피드에서 빠지고, 직접 열면 내용 없이 안내만 받는다. 여러 번 해도 같다.
        String aProfile = profileId(a.email());
        commentOk(a.client(), thesis, null, "차단될 사람의 댓글");
        assertThat(b.client().send("PUT", "/me/blocks/" + aProfile, null, Map.of()).status()).isEqualTo(204);
        assertThat(b.client().send("PUT", "/me/blocks/" + aProfile, null, Map.of()).status()).isEqualTo(204);
        assertThat(b.client().get("/me/blocks").data().path("items")).hasSize(1);
        assertThat(b.client().get("/me/blocks").data().path("items").get(0).path("publicProfileId").asString())
                .isEqualTo(aProfile);
        List<String> feed = new ArrayList<>();
        b.client().get("/posts?limit=100").data().path("items").forEach(item -> feed.add(item.path("postId").asString()));
        assertThat(feed).contains(thesis).doesNotContain(general, instrument);
        JsonNode direct = b.client().get("/posts/" + general).data();
        assertThat(direct.path("blockedAuthor").asBoolean()).isTrue();
        assertThat(direct.path("title").isNull()).isTrue();
        assertThat(direct.path("bodyMarkdown").isNull()).isTrue();
        assertThat(b.client().get("/posts/" + general + "/comments").data().path("items")).isEmpty();
        JsonNode blockedComment = b.client().get("/posts/" + thesis + "/comments").data().path("items").get(0);
        assertThat(blockedComment.path("blockedAuthor").asBoolean()).isTrue();
        assertThat(blockedComment.path("bodyMarkdown").isNull()).isTrue();
        // 차단은 한쪽만 적용된다.
        assertThat(a.client().get("/posts/" + thesis).data().path("blockedAuthor").asBoolean()).isFalse();
        assertThat(b.client().send("PUT", "/me/blocks/" + profileId(b.email()), null, Map.of()).status()).isEqualTo(400);
        assertThat(b.client().send("PUT", "/me/blocks/" + UUID.randomUUID(), null, Map.of()).status()).isEqualTo(404);
        assertThat(b.client().send("DELETE", "/me/blocks/" + aProfile, null, Map.of()).status()).isEqualTo(204);
        assertThat(b.client().get("/posts/" + general).data().path("title").asString()).isEqualTo("반도체 사이클 이야기");

        // 운영자가 숨긴 글: 작성자와 운영 권한자만 본다. 피드에는 없다.
        jdbc.sql("UPDATE community_post SET status = 'HIDDEN' WHERE id = ?")
                .param(UuidV7.toBytes(UUID.fromString(general)))
                .update();
        assertThat(b.client().get("/posts/" + general).status()).isEqualTo(404);
        assertThat(b.client().get("/posts/" + general + "/comments").status()).isEqualTo(404);
        JsonNode hidden = a.client().get("/posts/" + general).data();
        assertThat(hidden.path("status").asString()).isEqualTo("HIDDEN");
        assertThat(hidden.path("bodyMarkdown").isNull()).isFalse();
        assertThat(a.client().send("PATCH", "/posts/" + general, Map.of("title", "숨겨진 글 수정"),
                                Map.of("If-Match", a.client().get("/posts/" + general).etag()))
                        .status())
                .isEqualTo(403);
        List<String> afterHide = new ArrayList<>();
        a.client().get("/posts?limit=100").data().path("items").forEach(item -> afterHide.add(item.path("postId").asString()));
        assertThat(afterHide).doesNotContain(general);
        assertThat(community.post(new Viewer(userId(b.email()), true), UUID.fromString(general)).post().title())
                .isEqualTo("반도체 사이클 이야기");

        // 글·댓글은 사용자당 분당 5회.
        limiter.reset();
        for (int i = 0; i < 5; i++) {
            assertThat(createPost(b.client(), "자유", null, "연속 글 " + i, "본문").status()).isEqualTo(201);
            // 작성 시각이 같으면 순서를 단정할 수 없으므로 조금씩 흘려보낸다.
            clock.advance(Duration.ofMillis(10));
        }
        ApiClient.Response limited = createPost(b.client(), "자유", null, "여섯 번째", "본문");
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.errorCode()).isEqualTo("RATE_LIMITED");
        assertThat(limited.header("Retry-After")).isNotNull();
        assertThat(comment(b.client(), thesis, null, "댓글도 같은 한도").status()).isEqualTo(429);
        // 다른 사용자는 영향이 없고, 1분이 지나면 다시 된다.
        assertThat(createPost(a.client(), "자유", null, "다른 사람 글", "본문").status()).isEqualTo(201);
        clock.advance(Duration.ofSeconds(61));
        assertThat(createPost(b.client(), "자유", null, "1분 뒤", "본문").status()).isEqualTo(201);

        // 페이지: 최신순, 중복·누락 없음.
        List<String> paged = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 50; page++) {
            JsonNode data = a.client().get("/posts?tag=자유&q=연속&limit=2" + (cursor == null ? "" : "&cursor=" + cursor)).data();
            data.path("items").forEach(item -> paged.add(item.path("title").asString()));
            if (data.path("nextCursor").isNull()) {
                break;
            }
            cursor = data.path("nextCursor").asString();
        }
        assertThat(paged).containsExactly("연속 글 4", "연속 글 3", "연속 글 2", "연속 글 1", "연속 글 0");
        assertThat(a.client().get("/posts?tag=논리&limit=2&cursor=" + cursor).status()).isEqualTo(400);
    }
}
