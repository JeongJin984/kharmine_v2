package com.kharmine.mcp.tools;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PlanService.DraftInput;
import com.kharmine.common.application.portfolio.PlanService.DraftView;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioService.ItemLabel;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.portfolio.PlanTargets;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.mcp.authoring.AiAuthoringService;
import com.kharmine.mcp.authoring.AiAuthoringService.Cash;
import com.kharmine.mcp.authoring.AiAuthoringService.Created;
import com.kharmine.mcp.authoring.AiAuthoringService.Holding;
import com.kharmine.mcp.authoring.AiAuthoringService.NewAccount;
import com.kharmine.mcp.authoring.AiAuthoringService.PricesPendingException;
import com.kharmine.mcp.authoring.AiAuthoringService.Weight;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * AI가 쓸 수 있는 도구 전부 (SPEC 11.1, ADR 0031). 여기 없는 일(발행·수정·삭제·공개)은 AI가 할 수 없다.
 * 보유 수량·금액·시세는 어떤 응답에도 넣지 않는다(INV-23).
 */
@Component
public class McpTools {

    /** {@code permissions}는 그 사용자가 지금 가진 권한이다. */
    public record Caller(UUID userId, Set<String> permissions) {
    }

    /** 성공이면 {@code data}, 실패면 AI가 읽고 고칠 수 있는 {@code message}. */
    public record Result(ObjectNode data, String message, boolean error) {

        static Result ok(ObjectNode data) {
            return new Result(data, null, false);
        }

        static Result failed(String message) {
            return new Result(null, message, true);
        }
    }

    private interface Handler {

        ObjectNode run(UUID userId, JsonNode arguments);
    }

    private record Tool(ObjectNode definition, Set<String> permissions, Handler handler) {
    }

    private static final int SEARCH_LIMIT = 20;
    private static final Pattern REQUEST_KEY = Pattern.compile("[A-Za-z0-9._~-]{8,128}");
    private static final Pattern MARKET = Pattern.compile("[A-Z]{4}");
    private static final String REQUEST_KEY_SCHEMA = """
            {"type":"string","pattern":"^[A-Za-z0-9._~-]{8,128}$",
             "description":"중복 생성을 막는 키. 새로 만들 때마다 새 값을, 같은 요청을 다시 보낼 때는 같은 값을 쓴다."}""";

    private final LedgerService ledger;
    private final PortfolioService portfolios;
    private final PlanService plans;
    private final AiAuthoringService authoring;
    private final JsonMapper json;
    private final String publicOrigin;
    private final Map<String, Tool> tools = new LinkedHashMap<>();

    public McpTools(
            LedgerService ledger, PortfolioService portfolios, PlanService plans, AiAuthoringService authoring,
            JsonMapper json, @Value("${APP_PUBLIC_ORIGIN:http://localhost:8088}") String publicOrigin) {
        this.ledger = ledger;
        this.portfolios = portfolios;
        this.plans = plans;
        this.authoring = authoring;
        this.json = json;
        this.publicOrigin = publicOrigin;

        register("search_instruments", "종목 찾기", true, Set.of("portfolio:read:own"), """
                종목명 일부나 코드로 종목을 찾아 instrumentId를 얻는다. 가격은 나오지 않는다.""", """
                {"type":"object","additionalProperties":false,"required":["query"],"properties":{
                  "query":{"type":"string","minLength":1,"maxLength":50,"description":"종목명 일부 또는 종목 코드"},
                  "market":{"type":"string","description":"시장 코드로 좁힌다. 예: XKRX(코스피·코스닥), XNAS(나스닥)"}}}""",
                this::searchInstruments);
        register("list_portfolios", "포트폴리오 목록", true, Set.of("portfolio:read:own"), """
                사용자의 포트폴리오 이름·설명·상태를 본다. 금액과 수익률은 나오지 않는다.""", """
                {"type":"object","additionalProperties":false,"properties":{}}""",
                this::listPortfolios);
        register("get_portfolio_plan", "계획 보기", true, Set.of("portfolio:read:own"), """
                발행된 계획의 목표 비중과, 지금 작성 중인 초안(제목·요약·투자 논리·목표 비중)을 본다. \
                save_plan_draft를 부르기 전에 draftVersion을 얻는다.""", """
                {"type":"object","additionalProperties":false,"required":["portfolioId"],"properties":{
                  "portfolioId":{"type":"string","format":"uuid"}}}""",
                this::getPlan);
        register("create_portfolio", "빈 포트폴리오 만들기", false, Set.of("portfolio:write:own"), """
                자산을 담지 않은 새 포트폴리오를 만든다. 가상 자산까지 함께 만들려면 create_virtual_account를 쓴다.""", """
                {"type":"object","additionalProperties":false,"required":["requestKey","name"],"properties":{
                  "requestKey":%s,
                  "name":{"type":"string","minLength":1},
                  "description":{"type":"string"}}}""".formatted(REQUEST_KEY_SCHEMA),
                this::createPortfolio);
        register("create_virtual_account", "가상 계좌 만들기", false,
                Set.of("account:manage:own", "transaction:write:own", "portfolio:write:own"), """
                새 가상(연습용) 계좌를 만들고 보유 종목과 현금을 적는다. portfolioName을 주면 이 계좌를 담은 포트폴리오도 만든다. \
                방법은 둘 중 하나다. (1) totalKrw와 weights: 서버가 저장된 현재가로 수량을 계산하고 남는 돈은 원화 현금으로 둔다. \
                (2) holdings와 cash: 사용자가 말한 수량을 그대로 적는다. 기존 계좌나 실물 계좌는 바꿀 수 없다.""", """
                {"type":"object","additionalProperties":false,"required":["requestKey","name"],"properties":{
                  "requestKey":%s,
                  "name":{"type":"string","minLength":1,"description":"계좌 이름"},
                  "portfolioName":{"type":"string","minLength":1,"description":"주면 포트폴리오도 만든다"},
                  "portfolioDescription":{"type":"string"},
                  "totalKrw":{"type":"string","description":"원화 총액. 예: \\"10000000\\". weights와 함께 쓴다"},
                  "weights":{"type":"array","description":"합계가 정확히 100이어야 한다","items":{
                    "type":"object","additionalProperties":false,"required":["weightPct"],"properties":{
                      "instrumentId":{"type":"string","format":"uuid"},
                      "currency":{"type":"string","description":"현금이면 instrumentId 대신 통화. 예: KRW"},
                      "weightPct":{"type":"string","description":"비중(%%). 예: \\"30\\""}}}},
                  "holdings":{"type":"array","items":{
                    "type":"object","additionalProperties":false,"required":["instrumentId","quantity"],"properties":{
                      "instrumentId":{"type":"string","format":"uuid"},
                      "quantity":{"type":"string"},
                      "averageCost":{"type":"string","description":"평균 단가(상장 통화). 사용자가 말한 경우에만"}}}},
                  "cash":{"type":"array","items":{
                    "type":"object","additionalProperties":false,"required":["currency","amount"],"properties":{
                      "currency":{"type":"string"},"amount":{"type":"string"}}}}}}""".formatted(REQUEST_KEY_SCHEMA),
                this::createVirtualAccount);
        register("save_plan_draft", "계획 초안 저장", false, Set.of("portfolio:write:own"), """
                계획 초안(목표 비중·투자 논리)을 저장한다. 보내지 않은 항목은 그대로 두고, targets를 보내면 목록 전체를 바꾼다. \
                발행되지 않으며, 사용자가 화면에서 확인하고 직접 발행한다.""", """
                {"type":"object","additionalProperties":false,"required":["portfolioId","draftVersion"],"properties":{
                  "portfolioId":{"type":"string","format":"uuid"},
                  "draftVersion":{"type":"integer","description":"마지막으로 읽은 초안 버전. 그 사이 바뀌었으면 저장하지 않는다"},
                  "targets":{"type":"array","description":"발행하려면 합계가 정확히 100이어야 한다","items":{
                    "type":"object","additionalProperties":false,"required":["targetWeightPct"],"properties":{
                      "instrumentId":{"type":"string","format":"uuid"},
                      "currency":{"type":"string","description":"현금이면 instrumentId 대신 통화"},
                      "targetWeightPct":{"type":"string"},
                      "tolerancePp":{"type":"string","description":"허용 이탈폭(%p). 비우면 기본값"}}}},
                  "defaultTolerancePp":{"type":"string"},
                  "reportTitle":{"type":"string","maxLength":120},
                  "reportSummary":{"type":"string","maxLength":300},
                  "thesisMarkdown":{"type":"string","maxLength":50000,"description":"투자 논리 본문(Markdown)"},
                  "changeReason":{"type":"string","maxLength":500}}}""",
                this::saveDraft);
    }

    public List<ObjectNode> definitions() {
        return tools.values().stream().map(Tool::definition).toList();
    }

    public boolean exists(String name) {
        return tools.containsKey(name);
    }

    public Result call(Caller caller, String name, JsonNode arguments) {
        Tool tool = tools.get(name);
        if (!caller.permissions().containsAll(tool.permissions())) {
            return Result.failed("이 기능을 사용할 권한이 없습니다.");
        }
        try {
            return Result.ok(tool.handler().run(caller.userId(), arguments));
        } catch (PricesPendingException e) {
            return Result.failed("아직 최신 가격이 없는 종목이 있어 가격을 요청했습니다. 아무것도 만들지 않았습니다. "
                    + "10초쯤 뒤에 같은 인자로 다시 불러 주세요. 여러 번 해도 같으면 사용자에게 알려 주세요.");
        } catch (DomainException e) {
            String hint = e.code() == ErrorCode.VERSION_CONFLICT
                    ? " get_portfolio_plan으로 최신 초안을 읽고 사용자의 변경을 지우지 않게 다시 저장하세요." : "";
            return Result.failed(e.getMessage() + hint);
        }
    }

    // --- 읽기 ---

    private ObjectNode searchInstruments(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "query", "market");
        String query = args.requiredText("query").strip();
        if (query.codePointCount(0, query.length()) > 50) {
            throw Arguments.invalid("query", "50자까지 쓸 수 있습니다.");
        }
        String market = args.text("market");
        if (market != null && !MARKET.matcher(market).matches()) {
            throw Arguments.invalid("market", "XKRX 같은 시장 코드여야 합니다.");
        }
        ObjectNode result = json.createObjectNode();
        ArrayNode items = result.putArray("instruments");
        ledger.searchInstruments(market, query, SEARCH_LIMIT).forEach(row -> items.addObject()
                .put("instrumentId", row.id().toString())
                .put("symbol", row.symbol())
                .put("name", row.name())
                .put("market", row.venueMic())
                .put("currency", row.currency())
                .put("assetType", String.valueOf(row.assetType()))
                .put("fractionalAllowed", row.fractionalAllowed()));
        return result;
    }

    private ObjectNode listPortfolios(UUID userId, JsonNode arguments) {
        Arguments.of(arguments);
        ObjectNode result = json.createObjectNode();
        ArrayNode items = result.putArray("portfolios");
        for (PortfolioRow row : portfolios.rows(userId)) {
            items.addObject()
                    .put("portfolioId", row.id().toString())
                    .put("name", row.name())
                    .put("description", row.description())
                    .put("status", row.status().name())
                    .put("hasPublishedPlan", row.currentPlanVersionId() != null);
        }
        return result;
    }

    private ObjectNode getPlan(UUID userId, JsonNode arguments) {
        UUID portfolioId = Arguments.of(arguments, "portfolioId").requiredId("portfolioId");
        PortfolioRow portfolio = portfolios.row(userId, portfolioId);
        ObjectNode result = json.createObjectNode()
                .put("portfolioId", portfolio.id().toString())
                .put("name", portfolio.name())
                .put("status", portfolio.status().name());
        PlanVersionRow published = plans.currentPlan(portfolio);
        if (published == null) {
            result.putNull("publishedPlan");
        } else {
            // 발행된 본문은 읽지 않는다. 발행하면 초안이 같은 본문에서 이어지므로 초안으로 충분하다.
            result.putObject("publishedPlan")
                    .put("versionNumber", published.versionNo())
                    .put("reportTitle", published.reportTitle());
        }
        DraftView draft = plans.draft(userId, portfolioId);
        ObjectNode node = result.putObject("draft")
                .put("draftVersion", draft.draft().version())
                .put("reportTitle", draft.draft().reportTitle())
                .put("reportSummary", draft.draft().reportSummary())
                .put("thesisMarkdown", draft.draft().thesisMarkdown())
                .put("changeReason", draft.draft().changeReason())
                .put("defaultTolerancePp", draft.draft().defaultTolerancePp().stripTrailingZeros().toPlainString());
        ArrayNode targets = node.putArray("targets");
        draft.targets().forEach(target -> targets.add(target(target, draft.labels().get(target.key()))));
        return result;
    }

    private ObjectNode target(Target target, ItemLabel label) {
        ObjectNode node = json.createObjectNode();
        if (target.key().instrumentId() != null) {
            node.put("instrumentId", target.key().instrumentId().toString());
            if (label != null) {
                node.put("symbol", label.symbol()).put("name", label.name());
            }
        } else {
            node.put("currency", target.key().currency());
        }
        node.put("targetWeightPct", target.weightPct().stripTrailingZeros().toPlainString());
        if (target.tolerancePp() != null) {
            node.put("tolerancePp", target.tolerancePp().stripTrailingZeros().toPlainString());
        }
        return node;
    }

    // --- 쓰기 ---

    private ObjectNode createPortfolio(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "requestKey", "name", "description");
        Created created = authoring.createPortfolio(
                userId, args.requiredText("name"), args.text("description"), requestKey(args), hash(arguments));
        return portfolioResult(userId, created);
    }

    private ObjectNode createVirtualAccount(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "requestKey", "name", "portfolioName", "portfolioDescription",
                "totalKrw", "weights", "holdings", "cash");
        boolean byWeight = args.has("totalKrw") || args.has("weights");
        if (byWeight && (args.has("holdings") || args.has("cash"))) {
            throw Arguments.invalid("holdings", "totalKrw·weights와 holdings·cash는 함께 쓸 수 없습니다.");
        }
        List<Holding> holdings = args.list("holdings", "instrumentId", "quantity", "averageCost").stream()
                .map(item -> new Holding(
                        item.requiredId("instrumentId"), item.requiredDecimal("quantity"), item.decimal("averageCost")))
                .toList();
        List<Cash> cash = args.list("cash", "currency", "amount").stream()
                .map(item -> new Cash(currency(item), item.requiredDecimal("amount")))
                .toList();
        List<Weight> weights = args.list("weights", "instrumentId", "currency", "weightPct").stream()
                .map(item -> new Weight(key(item), item.requiredDecimal("weightPct")))
                .toList();
        String portfolioName = args.has("portfolioName") ? args.requiredText("portfolioName") : null;
        Created created = authoring.createAccount(
                userId,
                new NewAccount(
                        args.requiredText("name"), holdings, cash, byWeight ? args.requiredDecimal("totalKrw") : null,
                        weights, portfolioName, args.text("portfolioDescription")),
                requestKey(args), hash(arguments));
        ObjectNode result = portfolioName != null
                ? portfolioResult(userId, created)
                : json.createObjectNode()
                        .put("accountId", created.resourceId().toString())
                        .put("alreadyCreated", created.replayed())
                        .put("url", publicOrigin + "/accounts");
        if (created.mockPrices()) {
            result.put("notice", "데모(모의) 시세로 수량을 계산했습니다. 실제 가격이 아닙니다.");
        }
        return result;
    }

    private ObjectNode saveDraft(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "draftVersion", "targets", "defaultTolerancePp",
                "reportTitle", "reportSummary", "thesisMarkdown", "changeReason");
        UUID portfolioId = args.requiredId("portfolioId");
        // 저장은 draftVersion이 지금 버전일 때만 되므로, 그대로 두는 값은 여기서 읽은 것과 같다.
        DraftView current = plans.draft(userId, portfolioId);
        List<Target> targets = current.targets();
        if (args.has("targets")) {
            targets = new ArrayList<>();
            for (Arguments item : args.list("targets", "instrumentId", "currency", "targetWeightPct", "tolerancePp")) {
                targets.add(new Target(key(item), item.requiredDecimal("targetWeightPct"), item.decimal("tolerancePp")));
            }
        }
        DraftInput input = new DraftInput(
                null,
                targets,
                args.has("defaultTolerancePp")
                        ? args.decimal("defaultTolerancePp") : current.draft().defaultTolerancePp(),
                args.has("reportTitle") ? args.text("reportTitle") : current.draft().reportTitle(),
                args.has("reportSummary") ? args.text("reportSummary") : current.draft().reportSummary(),
                args.has("thesisMarkdown") ? args.text("thesisMarkdown") : current.draft().thesisMarkdown(),
                args.has("changeReason") ? args.text("changeReason") : current.draft().changeReason());
        DraftView saved = plans.saveDraft(userId, portfolioId, args.requiredInt("draftVersion"), input, true);
        return json.createObjectNode()
                .put("draftVersion", saved.draft().version())
                .put("targetWeightSum", saved.targetWeightSum().stripTrailingZeros().toPlainString())
                .put("weightSumIs100", saved.targetWeightSum().compareTo(PlanTargets.HUNDRED) == 0)
                .put("published", false)
                .put("reviewUrl", publicOrigin + "/portfolios/" + portfolioId + "/plan");
    }

    private ObjectNode portfolioResult(UUID userId, Created created) {
        // 다시 보낸 요청이면 그 사이 바뀌었을 수 있으므로 소유권을 확인하며 다시 읽는다.
        DraftView draft = plans.draft(userId, created.resourceId());
        return json.createObjectNode()
                .put("portfolioId", created.resourceId().toString())
                .put("draftVersion", draft.draft().version())
                .put("alreadyCreated", created.replayed())
                .put("url", publicOrigin + "/portfolios/" + created.resourceId());
    }

    // --- 도우미 ---

    private void register(
            String name, String title, boolean readOnly, Set<String> permissions, String description, String schema,
            Handler handler) {
        ObjectNode definition = json.createObjectNode()
                .put("name", name)
                .put("title", title)
                .put("description", description);
        definition.set("inputSchema", json.readTree(schema));
        definition.putObject("annotations")
                .put("readOnlyHint", readOnly)
                .put("destructiveHint", false)
                .put("idempotentHint", readOnly || schema.contains("\"requestKey\""))
                .put("openWorldHint", false);
        tools.put(name, new Tool(definition, permissions, handler));
    }

    private String hash(JsonNode arguments) {
        return OneTimeTokens.sha256Hex(json.writeValueAsString(arguments));
    }

    private static String requestKey(Arguments args) {
        String key = args.requiredText("requestKey");
        if (!REQUEST_KEY.matcher(key).matches()) {
            throw Arguments.invalid("requestKey", "영문·숫자·._~- 8~128자여야 합니다.");
        }
        return key;
    }

    private static TargetKey key(Arguments item) {
        if (item.has("instrumentId") == item.has("currency")) {
            throw Arguments.invalid("instrumentId", "instrumentId와 currency 중 하나만 써 주세요.");
        }
        return item.has("instrumentId")
                ? TargetKey.security(item.requiredId("instrumentId"))
                : TargetKey.parse("CASH:" + currency(item));
    }

    private static String currency(Arguments item) {
        String currency = item.requiredText("currency");
        if (!currency.matches("[A-Z]{3}")) {
            throw Arguments.invalid("currency", "KRW 같은 통화 코드여야 합니다.");
        }
        return currency;
    }
}
