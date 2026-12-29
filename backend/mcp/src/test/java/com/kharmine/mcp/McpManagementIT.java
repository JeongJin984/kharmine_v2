package com.kharmine.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioService.SlotShare;
import com.kharmine.common.application.report.ReportService;
import com.kharmine.common.application.report.ReportService.DraftInput;
import com.kharmine.common.application.report.ReportService.Template;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** 가상 자산의 조회·수정·삭제와 실물 차단 (AT-111~AT-116, INV-23). */
class McpManagementIT extends McpTestSupport {

    /** 실물 계좌·포트폴리오에 딸린 모든 자원의 ID. */
    private record Real(
            UUID account, UUID entry, UUID slot, UUID portfolio, UUID allocation, UUID report) {
    }

    @Autowired
    AssetAccountService accounts;

    @Autowired
    LedgerService ledger;

    @Autowired
    PortfolioService portfolios;

    @Autowired
    PlanService plans;

    @Autowired
    ReportService reports;

    @Autowired
    TransactionTemplate tx;

    // --- 계좌와 거래 ---

    @Test
    @DisplayName("AT-111 가상 계좌를 조회하고 고치고 지운다. 버전이나 이름이 다르면 거부한다")
    void at111_managesVirtualAccounts() {
        User user = user();
        String account = account(user, "연습", null);
        JsonNode listed = ok(user, "list_accounts", Map.of()).path("accounts");
        assertThat(listed.size()).isEqualTo(1);
        assertThat(listed.get(0).path("accountId").asString()).isEqualTo(account);
        assertThat(listed.get(0).path("version").asInt()).isZero();

        JsonNode renamed = ok(user, "update_virtual_account",
                Map.of("accountId", account, "version", 0, "name", "새 이름", "memo", "메모"));
        assertThat(renamed.path("name").asString()).isEqualTo("새 이름");
        assertThat(failed(user, "update_virtual_account", Map.of("accountId", account, "version", 0, "name", "x")))
                .contains("최신 내용을 다시 읽고");
        assertThat(failed(user, "update_virtual_account", Map.of("accountId", account, "version", 1)))
                .contains("하나 이상");
        ok(user, "update_virtual_account", Map.of("accountId", account, "version", 1, "status", "ARCHIVED"));
        assertThat(ok(user, "list_accounts", Map.of()).path("accounts").size()).isZero();
        assertThat(ok(user, "list_accounts", Map.of("status", "ARCHIVED")).path("accounts").size()).isEqualTo(1);

        assertThat(failed(user, "delete_virtual_account",
                Map.of("accountId", account, "version", 2, "confirmName", "연습"))).contains("지금 이름과 다릅니다");
        assertThat(count("asset_account WHERE owner_user_id = ?", user)).isEqualTo(1);
        ok(user, "delete_virtual_account", Map.of("accountId", account, "version", 2, "confirmName", "새 이름"));
        assertThat(count("asset_account WHERE owner_user_id = ?", user)).isZero();
        assertThat(count("ledger_entry WHERE owner_user_id = ?", user)).isZero();
    }

    @Test
    @DisplayName("AT-111 가상 거래를 적고 정정하고 지운다. 같은 요청 키는 한 번만 적고, 목록은 쪽으로 나뉜다")
    void at111_managesTransactions() {
        User user = user();
        String account = account(user, "거래", null);
        Map<String, Object> buy = new LinkedHashMap<>(Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "accountId", account, "entryType", "BUY",
                "instrumentId", stock.toString(), "quantity", "2", "unitPrice", "1000", "note", "첫 매수"));
        JsonNode bought = ok(user, "record_transaction", buy);
        assertThat(bought.path("note").asString()).isEqualTo("AI 작성 · 첫 매수");
        assertThat(bought.path("currency").asString()).isEqualTo("KRW");
        assertThat(ok(user, "record_transaction", buy).path("entryId")).isEqualTo(bought.path("entryId"));
        assertThat(quantity(user, account)).isEqualTo("5");

        String entry = bought.path("entryId").asString();
        int version = bought.path("version").asInt();
        JsonNode corrected = ok(user, "update_transaction",
                Map.of("entryId", entry, "version", version, "quantity", "4"));
        assertThat(corrected.path("quantity").asString()).isEqualTo("4");
        assertThat(corrected.path("unitPrice").asString()).isEqualTo("1000");
        assertThat(corrected.path("note").asString()).isEqualTo("AI 작성 · 첫 매수");
        assertThat(quantity(user, account)).isEqualTo("7");
        failed(user, "update_transaction", Map.of("entryId", entry, "version", version, "quantity", "9"));

        JsonNode first = ok(user, "list_transactions", Map.of("accountId", account, "limit", 2));
        assertThat(first.path("transactions").size()).isEqualTo(2);
        JsonNode second = ok(user, "list_transactions",
                Map.of("accountId", account, "limit", 2, "cursor", first.path("nextCursor").asString()));
        assertThat(second.path("transactions").size()).isEqualTo(1);
        assertThat(second.has("nextCursor")).isFalse();
        failed(user, "list_transactions", Map.of("accountId", account, "cursor", "AAAA"));

        ok(user, "delete_transaction", Map.of("entryId", entry, "version", corrected.path("version").asInt()));
        assertThat(quantity(user, account)).isEqualTo("3");
        assertThat(failed(user, "record_transaction", Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "accountId", account, "entryType", "SELL",
                "instrumentId", stock.toString(), "quantity", "100", "unitPrice", "1000"))).isNotBlank();
        assertThat(quantity(user, account)).isEqualTo("3");
    }

    @Test
    @DisplayName("AT-111 단가 대신 현재가로 적는다. 가격이 없으면 적지 않고 갱신만 접수한다")
    void at111_recordsAtTheStoredPrice() {
        jdbc.sql("DELETE FROM price_current WHERE instrument_id = ?").param(UuidV7.toBytes(stock)).update();
        User user = user();
        String account = account(user, "현재가", null);
        Map<String, Object> buy = Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "accountId", account, "entryType", "BUY",
                "instrumentId", stock.toString(), "quantity", "1", "atCurrentPrice", true, "affectsCash", false);
        assertThat(failed(user, "record_transaction", buy)).contains("가격을 요청");
        assertThat(quantity(user, account)).isEqualTo("3");
        drainWorker();
        JsonNode bought = ok(user, "record_transaction", buy);
        assertThat(new BigDecimal(bought.path("unitPrice").asString())).isPositive();
        assertThat(bought.path("notice").asString()).contains("모의");
        assertThat(failed(user, "record_transaction", Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "accountId", account, "entryType", "BUY",
                "instrumentId", stock.toString(), "quantity", "1", "atCurrentPrice", true, "tradeDate", "2026-01-02")))
                .contains("오늘 날짜");
    }

    // --- 실물 차단 ---

    @Test
    @DisplayName("AT-112 실물 자원의 ID로 어떤 도구를 불러도 없는 ID와 같은 답이고 아무것도 바뀌지 않는다")
    void at112_realResourcesLookMissingToEveryTool() {
        User user = user();
        Real real = real(user, "비밀실물");
        String virtual = account(user, "가상", "가상 포트폴리오");
        String ownPortfolio = virtual;
        JsonNode asset = ok(user, "list_assets", Map.of()).path("assets").get(0);
        String ownSlot = asset.path("assetSlotId").asString();
        String ownAccount = asset.path("accountId").asString();
        String ownAllocation = asset.path("allocations").get(0).path("allocationId").asString();
        String before = fingerprint(user);

        List<Map.Entry<String, Map<String, Object>>> calls = List.of(
                Map.entry("update_virtual_account", Map.of("accountId", real.account(), "version", 0, "name", "x")),
                Map.entry("delete_virtual_account",
                        Map.of("accountId", real.account(), "version", 0, "confirmName", "비밀실물 계좌")),
                Map.entry("list_assets", Map.of("accountId", real.account())),
                Map.entry("list_transactions", Map.of("accountId", real.account())),
                Map.entry("record_transaction", Map.of("requestKey", "req-real-1", "accountId", real.account(),
                        "entryType", "CASH_IN", "currency", "KRW", "cashAmount", "1")),
                Map.entry("record_transaction", Map.of("requestKey", "req-real-2", "accountId", ownAccount,
                        "entryType", "CASH_IN", "currency", "KRW", "cashAmount", "1", "portfolioId",
                        real.portfolio())),
                Map.entry("update_transaction", Map.of("entryId", real.entry(), "version", 0, "note", "x")),
                Map.entry("delete_transaction", Map.of("entryId", real.entry(), "version", 0)),
                Map.entry("get_portfolio", Map.of("portfolioId", real.portfolio())),
                Map.entry("update_portfolio", Map.of("portfolioId", real.portfolio(), "version", 0, "name", "x")),
                Map.entry("archive_portfolio",
                        Map.of("portfolioId", real.portfolio(), "version", 0, "confirmName", "비밀실물 포트폴리오")),
                Map.entry("delete_portfolio",
                        Map.of("portfolioId", real.portfolio(), "version", 0, "confirmName", "비밀실물 포트폴리오")),
                Map.entry("allocate_assets", Map.of("portfolioId", real.portfolio(),
                        "assets", List.of(Map.of("assetSlotId", ownSlot)))),
                Map.entry("allocate_assets", Map.of("portfolioId", ownPortfolio,
                        "assets", List.of(Map.of("assetSlotId", real.slot())))),
                Map.entry("change_allocation",
                        Map.of("allocationId", real.allocation(), "version", 0, "quantity", "1")),
                Map.entry("change_allocation",
                        Map.of("allocationId", ownAllocation, "version", 0, "toPortfolioId", real.portfolio())),
                Map.entry("remove_allocation", Map.of("allocationId", real.allocation(), "version", 0)),
                Map.entry("get_portfolio_plan", Map.of("portfolioId", real.portfolio())),
                Map.entry("save_plan_draft",
                        Map.of("portfolioId", real.portfolio(), "draftVersion", 0, "reportTitle", "x")),
                Map.entry("list_reports", Map.of("portfolioId", real.portfolio())),
                Map.entry("get_report", Map.of("reportId", real.report())),
                Map.entry("create_report", Map.of("requestKey", "req-real-3", "portfolioId", real.portfolio())),
                Map.entry("save_report_draft",
                        Map.of("reportId", real.report(), "draftVersion", 1, "reportTitle", "x")),
                Map.entry("update_report", Map.of("reportId", real.report(), "version", 0, "status", "ARCHIVED")),
                Map.entry("delete_report", Map.of("reportId", real.report(), "version", 0)));

        String realIds = String.join("|", real.account().toString(), real.entry().toString(), real.slot().toString(),
                real.portfolio().toString(), real.allocation().toString(), real.report().toString());
        Set<String> covered = new TreeSet<>();
        for (Map.Entry<String, Map<String, Object>> call : calls) {
            covered.add(call.getKey());
            String blocked = failed(user, call.getKey(), call.getValue());
            Map<?, ?> missing = JSON.readValue(
                    JSON.writeValueAsString(call.getValue()).replaceAll(realIds, UUID.randomUUID().toString()), Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> arguments = (Map<String, Object>) missing;
            assertThat(blocked).as(call.getKey()).contains("찾을 수 없습니다")
                    .isEqualTo(failed(user, call.getKey(), arguments));
        }
        // ID를 받는 도구가 늘면 이 표에도 넣어야 한다.
        Set<String> takingIds = new TreeSet<>();
        post(request(1, "tools/list", null), bearer(user.key())).result().path("tools").forEach(tool -> {
            JsonNode properties = tool.path("inputSchema").path("properties");
            if (List.of("accountId", "entryId", "portfolioId", "allocationId", "reportId").stream()
                    .anyMatch(properties::has)) {
                takingIds.add(tool.path("name").asString());
            }
        });
        assertThat(covered).isEqualTo(takingIds);
        assertThat(fingerprint(user)).isEqualTo(before);

        for (String list : List.of("list_accounts", "list_assets", "list_portfolios", "list_reports")) {
            assertThat(ok(user, list, Map.of()).toString()).as(list).doesNotContain("비밀실물")
                    .doesNotContain(realIds.split("\\|"));
        }
        // 실물 현금 777,777,777원은 합계에도 없다.
        jdbc.sql("DELETE FROM price_current WHERE instrument_id = ?").param(UuidV7.toBytes(stock)).update();
        assertThat(new BigDecimal(ok(user, "list_assets", Map.of()).path("knownValueKrw").asString()))
                .isEqualByComparingTo("500000");
    }

    @Test
    @DisplayName("AT-113 실물 자산을 담았다가 해제하거나 그 계좌를 지운 포트폴리오도 막는다")
    void at113_onceRealAlwaysHidden() {
        User user = user();
        Real real = real(user, "예전");
        assertThat(ok(user, "list_portfolios", Map.of()).path("portfolios").size()).isZero();
        portfolios.end(user.id(), real.allocation(), 0);
        assertThat(failed(user, "get_portfolio_plan", Map.of("portfolioId", real.portfolio()))).contains("찾을 수 없습니다");
        accounts.delete(user.id(), real.account(), 0);
        assertThat(failed(user, "get_report", Map.of("reportId", real.report()))).contains("찾을 수 없습니다");
        assertThat(ok(user, "list_portfolios", Map.of()).path("portfolios").size()).isZero();
    }

    @Test
    @DisplayName("AT-113 예전에 실물과 섞인 포트폴리오에 담긴 가상 계좌는 읽기만 된다. 그 포트폴리오 이름은 나오지 않는다")
    void at113_virtualAccountInsideAMixedPortfolioIsReadOnly() {
        User user = user();
        Real real = real(user, "섞임");
        String portfolio = account(user, "가상", "가상 포트폴리오");
        JsonNode asset = ok(user, "list_assets", Map.of()).path("assets").get(0);
        // 섞는 것을 막기 전에 만들어진 자료를 흉내 낸다.
        jdbc.sql("UPDATE portfolio_allocation SET portfolio_id = ? WHERE portfolio_id = ?")
                .params(UuidV7.toBytes(real.portfolio()), UuidV7.toBytes(UUID.fromString(portfolio))).update();
        String listed = ok(user, "list_assets", Map.of()).toString();
        assertThat(listed).contains(asset.path("assetSlotId").asString()).doesNotContain("섞임");

        String account = asset.path("accountId").asString();
        String before = fingerprint(user);
        assertThat(failed(user, "record_transaction", Map.of("requestKey", "req-mixed-1", "accountId", account,
                "entryType", "CASH_IN", "currency", "KRW", "cashAmount", "1"))).contains("화면에서 직접");
        assertThat(failed(user, "delete_virtual_account",
                Map.of("accountId", account, "version", 0, "confirmName", "가상"))).contains("화면에서 직접");
        assertThat(fingerprint(user)).isEqualTo(before);
    }

    @Test
    @DisplayName("AT-116 사용자가 실물 자산을 담는 중에 AI가 쓰면, 기다렸다가 거부한다")
    void at116_realAssetWinsTheRace() throws Exception {
        User user = user();
        Real real = real(user, "경합");
        UUID target = portfolios.create(user.id(), "빈 것", null).id();
        portfolios.end(user.id(), real.allocation(), 0);
        List<CompletableFuture<String>> attempts = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            portfolios.allocate(user.id(), target, List.of(new SlotShare(real.slot(), null)));
            attempts.add(CompletableFuture.supplyAsync(() -> failed(user, "save_plan_draft",
                    Map.of("portfolioId", target, "draftVersion", 0, "reportTitle", "AI가 끼어듦"))));
            try {
                Thread.sleep(700);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            assertThat(attempts.getFirst()).isNotDone();
        });
        assertThat(attempts.getFirst().get(20, TimeUnit.SECONDS)).contains("찾을 수 없습니다");
        assertThat(plans.draft(user.id(), target).draft().version()).isZero();
    }

    // --- 포트폴리오 ---

    @Test
    @DisplayName("AT-114 가상 포트폴리오의 평가액·비중·이탈·수익률을 준다. 현재가 항목은 없다")
    void at114_showsValuationWithoutPriceFields() {
        User user = user();
        String portfolio = account(user, "평가", "평가 포트폴리오");
        ok(user, "get_portfolio", Map.of("portfolioId", portfolio));
        drainWorker();
        JsonNode view = ok(user, "get_portfolio", Map.of("portfolioId", portfolio));
        assertThat(new BigDecimal(view.path("totalValueKrw").asString())).isGreaterThan(new BigDecimal("500000"));
        assertThat(view.path("notice").asString()).contains("모의");
        JsonNode item = view.path("items").valueStream().filter(node -> node.has("instrumentId")).findFirst().orElseThrow();
        assertThat(item.path("quantity").asString()).isEqualTo("3");
        assertThat(item.path("averageCost").asString()).isEqualTo("1000");
        assertThat(item.path("returnPct").isString()).isTrue();
        BigDecimal weights = view.path("items").valueStream()
                .map(node -> new BigDecimal(node.path("currentWeightPct").asString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(weights).isBetween(new BigDecimal("99.99"), new BigDecimal("100.01"));
        for (String tool : List.of("list_portfolios", "list_assets", "list_accounts")) {
            assertThat(ok(user, tool, Map.of()).toString()).doesNotContainIgnoringCase("price\"");
        }
        assertThat(view.toString()).doesNotContainIgnoringCase("price\"").doesNotContain("fxRate");
    }

    @Test
    @DisplayName("AT-114 이름을 고치고, 자산을 담고 바꾸고 옮기고 빼고, 보관한다")
    void at114_managesPortfoliosAndAllocations() {
        User user = user();
        account(user, "배정", null);
        JsonNode asset = ok(user, "list_assets", Map.of()).path("assets").valueStream()
                .filter(node -> node.has("instrumentId")).findFirst().orElseThrow();
        String slot = asset.path("assetSlotId").asString();
        String first = portfolio(user, "첫째");
        String second = portfolio(user, "둘째");

        JsonNode view = ok(user, "allocate_assets", Map.of(
                "portfolioId", first, "assets", List.of(Map.of("assetSlotId", slot, "quantity", "2"))));
        JsonNode allocation = view.path("allocations").get(0);
        assertThat(allocation.path("quantity").asString()).isEqualTo("2");
        view = ok(user, "change_allocation", Map.of(
                "allocationId", allocation.path("allocationId").asString(), "version", 0, "quantity", "1"));
        allocation = view.path("allocations").get(0);
        assertThat(allocation.path("quantity").asString()).isEqualTo("1");
        assertThat(failed(user, "change_allocation", Map.of(
                "allocationId", allocation.path("allocationId").asString(), "version", 0, "quantity", "1",
                "whole", true))).contains("하나만");
        view = ok(user, "change_allocation", Map.of(
                "allocationId", allocation.path("allocationId").asString(), "version", 0, "toPortfolioId", second));
        assertThat(view.path("portfolioId").asString()).isEqualTo(second);
        allocation = view.path("allocations").get(0);
        view = ok(user, "remove_allocation", Map.of(
                "allocationId", allocation.path("allocationId").asString(), "version", 0));
        assertThat(view.path("allocations").size()).isZero();

        int version = ok(user, "get_portfolio", Map.of("portfolioId", first)).path("version").asInt();
        view = ok(user, "update_portfolio", Map.of("portfolioId", first, "version", version, "name", "바꾼 이름"));
        assertThat(view.path("name").asString()).isEqualTo("바꾼 이름");
        version = view.path("version").asInt();
        assertThat(failed(user, "archive_portfolio",
                Map.of("portfolioId", first, "version", version, "confirmName", "첫째"))).contains("지금 이름과 다릅니다");
        view = ok(user, "archive_portfolio",
                Map.of("portfolioId", first, "version", version, "confirmName", "바꾼 이름"));
        assertThat(view.path("status").asString()).isEqualTo("ARCHIVED");
    }

    @Test
    @DisplayName("AT-118 가상 포트폴리오를 이름을 확인하고 지운다. 계좌의 자산은 남는다")
    void at118_deletesPortfolio() {
        User user = user();
        account(user, "삭제 시험", null);
        String portfolio = portfolio(user, "지울 것");
        JsonNode asset = ok(user, "list_assets", Map.of()).path("assets").valueStream()
                .filter(node -> node.has("instrumentId")).findFirst().orElseThrow();
        ok(user, "allocate_assets", Map.of("portfolioId", portfolio,
                "assets", List.of(Map.of("assetSlotId", asset.path("assetSlotId").asString()))));
        int assets = ok(user, "list_assets", Map.of()).path("assets").size();
        int version = ok(user, "get_portfolio", Map.of("portfolioId", portfolio)).path("version").asInt();

        assertThat(failed(user, "delete_portfolio",
                Map.of("portfolioId", portfolio, "version", version, "confirmName", "다른 것"))).contains("지금 이름과 다릅니다");
        failed(user, "delete_portfolio",
                Map.of("portfolioId", portfolio, "version", version + 1, "confirmName", "지울 것"));
        assertThat(ok(user, "delete_portfolio",
                Map.of("portfolioId", portfolio, "version", version, "confirmName", "지울 것"))
                .path("deleted").asBoolean()).isTrue();

        failed(user, "get_portfolio", Map.of("portfolioId", portfolio));
        assertThat(ok(user, "list_assets", Map.of()).path("assets").size()).isEqualTo(assets);
    }

    // --- 리포트 ---

    @Test
    @DisplayName("AT-115 리포트 초안을 만들고 고치고 태그를 바꾸고 보관하고 지운다. 발행되지 않고 AI가 썼다는 표시가 붙는다")
    void at115_managesReports() {
        User user = user();
        String portfolio = portfolio(user, "리포트용");
        Map<String, Object> body = Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "portfolioId", portfolio, "reportTitle", "분석",
                "bodyMarkdown", "## 근거", "tags", List.of("반도체"), "instrumentIds", List.of(stock.toString()));
        JsonNode created = ok(user, "create_report", body);
        String report = created.path("reportId").asString();
        assertThat(ok(user, "create_report", body).path("reportId").asString()).isEqualTo(report);
        assertThat(created.path("latestRevisionNumber").isNull()).isTrue();
        assertThat(created.path("publicToMembers").asBoolean(true)).isFalse();
        assertThat(created.path("tags").get(0).asString()).isEqualTo("반도체");
        UUID id = UUID.fromString(report);
        assertThat(reports.draft(user.id(), id).aiWritten()).isTrue();

        int draft = created.path("draft").path("draftVersion").asInt();
        JsonNode saved = ok(user, "save_report_draft",
                Map.of("reportId", report, "draftVersion", draft, "reportSummary", "요약"));
        assertThat(saved.path("draft").path("bodyMarkdown").asString()).isEqualTo("## 근거");
        failed(user, "save_report_draft", Map.of("reportId", report, "draftVersion", draft, "reportSummary", "x"));
        reports.saveDraft(user.id(), id, draft + 1, new DraftInput(null, "내가 고침", null, "본문"));
        assertThat(reports.draft(user.id(), id).aiWritten()).isFalse();
        assertThat(ok(user, "list_reports", Map.of("limit", 1)).path("reports").get(0).path("title").asString())
                .isEqualTo("내가 고침");

        int version = version(user, report);
        JsonNode updated = ok(user, "update_report",
                Map.of("reportId", report, "version", version, "tags", List.of(), "status", "ARCHIVED"));
        assertThat(updated.path("tags").size()).isZero();
        assertThat(updated.path("instruments").size()).isEqualTo(1);
        assertThat(ok(user, "list_reports", Map.of()).path("reports").size()).isZero();
        assertThat(ok(user, "list_reports", Map.of("status", "ARCHIVED")).path("reports").size()).isEqualTo(1);
        ok(user, "delete_report", Map.of("reportId", report, "version", version(user, report)));
        assertThat(failed(user, "get_report", Map.of("reportId", report))).contains("찾을 수 없습니다");
    }

    @Test
    @DisplayName("AT-115 다른 회원에게 공개 중인 리포트의 태그와 종목은 바꾸지 못하고, 초안은 쓸 수 있다")
    void at115_cannotChangeWhatOtherMembersSee() {
        User user = user();
        String portfolio = portfolio(user, "공개용");
        String report = ok(user, "create_report", Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "portfolioId", portfolio, "reportTitle", "공개 글"))
                .path("reportId").asString();
        jdbc.sql("UPDATE portfolio_report SET visibility = 'PUBLIC' WHERE id = ?")
                .param(UuidV7.toBytes(UUID.fromString(report))).update();
        assertThat(failed(user, "update_report",
                Map.of("reportId", report, "version", version(user, report), "tags", List.of("몰래"))))
                .contains("공개 중인");
        assertThat(failed(user, "update_report",
                Map.of("reportId", report, "version", version(user, report), "instrumentIds",
                        List.of(stock.toString())))).contains("공개 중인");
        ok(user, "save_report_draft", Map.of("reportId", report, "draftVersion", 1, "bodyMarkdown", "초안"));
        assertThat(failed(user, "update_report", Map.of("reportId", report, "version", 0, "visibility", "PUBLIC")))
                .contains("모르는 인자");
    }

    // --- 도우미 ---

    /** 종목 3주(단가 1,000)와 원화 50만을 가진 가상 계좌. @return 포트폴리오를 만들었으면 그 ID, 아니면 계좌 ID */
    private String account(User user, String name, String portfolioName) {
        Map<String, Object> body = new LinkedHashMap<>(Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "name", name,
                "holdings", List.of(Map.of("instrumentId", stock.toString(), "quantity", "3", "averageCost", "1000")),
                "cash", List.of(Map.of("currency", "KRW", "amount", "500000"))));
        if (portfolioName != null) {
            body.put("portfolioName", portfolioName);
        }
        return ok(user, "create_virtual_account", body)
                .path(portfolioName == null ? "accountId" : "portfolioId").asString();
    }

    private String portfolio(User user, String name) {
        return ok(user, "create_portfolio", Map.of("requestKey", "req-" + UUID.randomUUID(), "name", name))
                .path("portfolioId").asString();
    }

    private int version(User user, String report) {
        return ok(user, "get_report", Map.of("reportId", report)).path("version").asInt();
    }

    private String quantity(User user, String account) {
        return ok(user, "list_assets", Map.of("accountId", account)).path("assets").valueStream()
                .filter(node -> node.has("instrumentId")).findFirst().orElseThrow().path("quantity").asString();
    }

    /** 화면(불러오기)으로 만든 실물 계좌와 그 포트폴리오·리포트. */
    private Real real(User user, String name) {
        UUID account = accounts.create(user.id(), name + " 계좌", null, null, null, AssetAccountKind.REAL).id();
        var entry = ledger.record(user.id(), new TransactionInput(account, new LedgerLine(
                EntryType.CASH_IN, LocalDate.of(2026, 12, 1), null, "KRW", null, null, null, null,
                new BigDecimal("777777777"), false, null, null), null));
        UUID slot = entry.changedHoldings().getFirst().assetSlotId();
        UUID portfolio = portfolios.create(user.id(), name + " 포트폴리오", null).id();
        UUID allocation = portfolios.allocate(user.id(), portfolio, List.of(new SlotShare(slot, null))).getFirst().id();
        UUID report = reports.create(user.id(), portfolio, Template.BLANK, List.of(name), List.of());
        reports.saveDraft(user.id(), report, 0, new DraftInput(null, name + " 리포트", null, "본문"));
        return new Real(account, entry.entry().entryId(), slot, portfolio, allocation, report);
    }

    /** 이 사용자의 자료가 하나라도 바뀌면 달라지는 값. */
    private String fingerprint(User user) {
        StringBuilder result = new StringBuilder();
        for (String table : List.of(
                "asset_account", "ledger_entry", "portfolio", "portfolio_allocation", "portfolio_report")) {
            result.append(table).append('=').append(jdbc.sql("""
                            SELECT CONCAT(COUNT(*), '/', COALESCE(SUM(version), 0), '/', COALESCE(MAX(updated_at), ''))
                            FROM %s WHERE owner_user_id = ?""".formatted(table))
                    .param(UuidV7.toBytes(user.id())).query(String.class).single()).append(' ');
        }
        for (String table : List.of("portfolio_plan_draft d JOIN portfolio p ON p.id = d.portfolio_id",
                "portfolio_report_draft d JOIN portfolio_report p ON p.id = d.report_id")) {
            result.append(jdbc.sql("SELECT SUM(d.version) FROM " + table + " WHERE p.owner_user_id = ?")
                    .param(UuidV7.toBytes(user.id())).query(String.class).single()).append(' ');
        }
        return result.toString();
    }
}
