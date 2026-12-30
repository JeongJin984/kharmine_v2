package com.kharmine.mcp.tools;

import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.mcp.authoring.AiAuthoringService.PricesPendingException;
import com.kharmine.mcp.tools.Tool.Effect;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * AI가 쓸 수 있는 도구 전부 (SPEC 11.1, ADR 0032). 여기 없는 일(발행·공개)은 AI가 할 수 없고,
 * 실물 자원은 {@link com.kharmine.mcp.scope.VirtualScope}가 막는다(INV-23).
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

    private static final int SEARCH_LIMIT = 20;
    private static final Pattern MARKET = Pattern.compile("[A-Z]{4}");

    private final LedgerService ledger;
    private final JsonMapper json;
    private final Map<String, Tool> tools = new LinkedHashMap<>();

    McpTools(
            LedgerService ledger, JsonMapper json, AccountTools accounts, PortfolioTools portfolios,
            ReportTools reports) {
        this.ledger = ledger;
        this.json = json;
        add(new Tool("search_instruments", "종목 찾기", Effect.READ, Set.of("portfolio:read:own"), """
                종목명 일부나 코드로 종목을 찾아 instrumentId를 얻는다. 가격은 나오지 않는다.""", """
                {"type":"object","additionalProperties":false,"required":["query"],"properties":{
                  "query":{"type":"string","minLength":1,"maxLength":50,"description":"종목명 일부 또는 종목 코드"},
                  "market":{"type":"string","description":"시장 코드로 좁힌다. 예: XKRX(코스피·코스닥), XNAS(나스닥), XNYS(뉴욕·아멕스)"}}}""",
                this::searchInstruments));
        for (Tool.Group group : List.of(accounts, portfolios, reports)) {
            group.tools().forEach(this::add);
        }
    }

    private void add(Tool tool) {
        if (tools.putIfAbsent(tool.name(), tool) != null) {
            throw new IllegalStateException("Duplicate tool " + tool.name());
        }
    }

    public List<ObjectNode> definitions() {
        return tools.values().stream().map(this::definition).toList();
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
            return Result.failed("아직 최신 가격이 없는 종목이 있어 가격을 요청했습니다. 아무것도 저장하지 않았습니다. "
                    + "10초쯤 뒤에 같은 인자로 다시 불러 주세요. 여러 번 해도 같으면 사용자에게 알려 주세요.");
        } catch (DomainException e) {
            String hint = e.code() == ErrorCode.VERSION_CONFLICT
                    ? " 최신 내용을 다시 읽고, 그 사이 사용자가 바꾼 것을 지우지 않게 다시 저장하세요." : "";
            return Result.failed(e.getMessage() + hint);
        }
    }

    private ObjectNode definition(Tool tool) {
        ObjectNode definition = json.createObjectNode()
                .put("name", tool.name())
                .put("title", tool.title())
                .put("description", tool.description());
        definition.set("inputSchema", json.readTree(tool.schema()));
        // 요청 키나 버전이 있어 같은 호출을 되풀이해도 한 번만 적용된다.
        definition.putObject("annotations")
                .put("readOnlyHint", tool.effect() == Effect.READ)
                .put("destructiveHint", tool.effect() == Effect.CHANGE)
                .put("idempotentHint", true)
                .put("openWorldHint", false);
        return definition;
    }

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
}
