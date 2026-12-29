package com.kharmine.mcp.tools;

import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.ledger.LedgerStore.EntryFilter;
import com.kharmine.common.application.ledger.LedgerStore.EntryPosition;
import com.kharmine.common.application.ledger.LedgerStore.EntryRow;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.marketdata.AssetQueryService;
import com.kharmine.common.application.marketdata.AssetQueryService.AssetRow;
import com.kharmine.common.application.marketdata.MarketDataRequestService;
import com.kharmine.common.application.marketdata.MarketDataRequestService.Scope;
import com.kharmine.common.application.portfolio.AllocationShares.Destination;
import com.kharmine.common.application.portfolio.AllocationShares.Reduction;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.portfolio.PortfolioReturns.ItemReturn;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import com.kharmine.common.domain.valuation.AssetValuation.Summary;
import com.kharmine.mcp.authoring.AiAuthoringService;
import com.kharmine.mcp.authoring.AiAuthoringService.Cash;
import com.kharmine.mcp.authoring.AiAuthoringService.Created;
import com.kharmine.mcp.authoring.AiAuthoringService.Holding;
import com.kharmine.mcp.authoring.AiAuthoringService.NewAccount;
import com.kharmine.mcp.authoring.AiAuthoringService.Weight;
import com.kharmine.mcp.scope.VirtualScope;
import com.kharmine.mcp.tools.Tool.Effect;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 가상 계좌, 그 안의 자산과 거래. */
@Component
class AccountTools implements Tool.Group {

    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");
    private static final AssetQueryService.Filter EVERYTHING =
            new AssetQueryService.Filter(null, null, null, null, null, null);

    private final VirtualScope scope;
    private final AssetAccountService accounts;
    private final LedgerService ledger;
    private final AssetQueryService assets;
    private final MarketDataRequestService marketData;
    private final AiAuthoringService authoring;
    private final Idempotency idempotency;
    private final ToolSupport support;
    private final Clock clock;

    AccountTools(
            VirtualScope scope, AssetAccountService accounts, LedgerService ledger, AssetQueryService assets,
            MarketDataRequestService marketData, AiAuthoringService authoring, Idempotency idempotency,
            ToolSupport support, Clock clock) {
        this.scope = scope;
        this.accounts = accounts;
        this.ledger = ledger;
        this.assets = assets;
        this.marketData = marketData;
        this.authoring = authoring;
        this.idempotency = idempotency;
        this.support = support;
        this.clock = clock;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("list_accounts", "가상 계좌 목록", Effect.READ, Set.of("account:read:own"), """
                        사용자의 가상(연습용) 계좌와 평가액을 본다. 실물 계좌는 나오지 않는다.""", """
                        {"type":"object","additionalProperties":false,"properties":{
                          "status":{"type":"string","enum":["ACTIVE","ARCHIVED"],"description":"기본 ACTIVE"}}}""",
                        this::listAccounts),
                new Tool("create_virtual_account", "가상 계좌 만들기", Effect.ADD,
                        Set.of("account:manage:own", "transaction:write:own", "portfolio:write:own"), """
                        새 가상(연습용) 계좌를 만들고 보유 종목과 현금을 적는다. portfolioName을 주면 이 계좌를 담은 포트폴리오도 만든다. \
                        방법은 둘 중 하나다. (1) totalKrw와 weights: 서버가 저장된 현재가로 수량을 계산하고 남는 돈은 원화 현금으로 둔다. \
                        (2) holdings와 cash: 사용자가 말한 수량을 그대로 적는다.""", """
                        {"type":"object","additionalProperties":false,"required":["requestKey","name"],"properties":{
                          "requestKey":%s,
                          "name":{"type":"string","minLength":1,"description":"계좌 이름"},
                          "portfolioName":{"type":"string","minLength":1,"description":"주면 포트폴리오도 만든다"},
                          "portfolioDescription":{"type":"string"},
                          "totalKrw":{"type":"string","description":"원화 총액. 예: \\"10000000\\". weights와 함께 쓴다"},
                          "weights":{"type":"array","description":"합계가 정확히 100이어야 한다","items":{
                            "type":"object","additionalProperties":false,"required":["weightPct"],"properties":{
                              "instrumentId":%s,
                              "currency":{"type":"string","description":"현금이면 instrumentId 대신 통화. 예: KRW"},
                              "weightPct":{"type":"string","description":"비중(%%). 예: \\"30\\""}}}},
                          "holdings":{"type":"array","items":{
                            "type":"object","additionalProperties":false,"required":["instrumentId","quantity"],"properties":{
                              "instrumentId":%s,
                              "quantity":{"type":"string"},
                              "averageCost":{"type":"string","description":"평균 단가(상장 통화). 사용자가 말한 경우에만"}}}},
                          "cash":{"type":"array","items":{
                            "type":"object","additionalProperties":false,"required":["currency","amount"],"properties":{
                              "currency":{"type":"string"},"amount":{"type":"string"}}}}}}"""
                                .formatted(ToolSupport.REQUEST_KEY, ToolSupport.ID, ToolSupport.ID),
                        this::createAccount),
                new Tool("update_virtual_account", "가상 계좌 고치기", Effect.CHANGE, Set.of("account:manage:own"), """
                        가상 계좌의 이름·기관명·메모를 바꾸거나 보관(ARCHIVED)·보관 해제(ACTIVE)한다. 보내지 않은 항목은 그대로 둔다. \
                        보관하면 그 계좌 자산의 포트폴리오 배정이 끝나고, 보관을 풀어도 돌아오지 않는다.""", """
                        {"type":"object","additionalProperties":false,"required":["accountId","version"],"properties":{
                          "accountId":%s,"version":%s,
                          "name":{"type":"string","minLength":1},
                          "institutionLabel":{"type":"string"},
                          "memo":{"type":"string"},
                          "tradeAffectsCashDefault":{"type":"boolean","description":"매수·매도가 현금을 바꾸는 것이 기본인지"},
                          "status":{"type":"string","enum":["ACTIVE","ARCHIVED"]}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::updateAccount),
                new Tool("delete_virtual_account", "가상 계좌 지우기", Effect.CHANGE, Set.of("account:manage:own"), """
                        가상 계좌와 그 거래 이력을 모두 지운다. 되돌릴 수 없으므로 먼저 계좌 이름을 보여 주고 사용자에게 확인받는다. \
                        남겨 두고 숨기기만 하려면 update_virtual_account로 보관한다.""", """
                        {"type":"object","additionalProperties":false,"required":["accountId","version","confirmName"],
                         "properties":{
                          "accountId":%s,"version":%s,
                          "confirmName":{"type":"string","description":"지울 계좌의 지금 이름을 그대로"}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::deleteAccount),
                new Tool("list_assets", "가상 자산 보기", Effect.READ, Set.of("account:read:own"), """
                        활성 가상 계좌의 보유 종목·현금을 수량, 평균 단가, 원화 평가액, 수익률과 함께 본다. \
                        포트폴리오에 배정할 때 쓰는 assetSlotId와 남은 수량도 나온다. 실물 자산은 합계에도 없다.""", """
                        {"type":"object","additionalProperties":false,"properties":{
                          "accountId":%s}}""".formatted(ToolSupport.ID),
                        this::listAssets),
                new Tool("list_transactions", "가상 계좌 거래 보기", Effect.READ, Set.of("transaction:read:own"), """
                        가상 계좌 하나의 거래를 최근 것부터 본다.""", """
                        {"type":"object","additionalProperties":false,"required":["accountId"],"properties":{
                          "accountId":%s,
                          "instrumentId":%s,
                          "entryType":{"type":"string","enum":%s},
                          "from":{"type":"string","format":"date"},
                          "to":{"type":"string","format":"date","description":"이 날짜는 빼고"},
                          "limit":{"type":"integer","minimum":1,"maximum":100},
                          "cursor":{"type":"string","description":"앞 응답의 nextCursor"}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.ID, entryTypes()),
                        this::listTransactions),
                new Tool("record_transaction", "가상 거래 적기", Effect.ADD, Set.of("transaction:write:own"), """
                        가상 계좌에 거래를 적는다. 실제 주문이 아니다. 필요한 항목은 유형마다 다르다. \
                        OPENING_POSITION·BUY·SELL: instrumentId, quantity, unitPrice(또는 atCurrentPrice). \
                        CASH_IN·CASH_OUT·FEE·TAX: currency, cashAmount. DIVIDEND: instrumentId, cashAmount. \
                        ADJUSTMENT: instrumentId나 currency, adjustmentTarget(맞출 값), note(사유).""", """
                        {"type":"object","additionalProperties":false,"required":["requestKey","accountId","entryType"],
                         "properties":{
                          "requestKey":%s,
                          "accountId":%s,
                          "entryType":{"type":"string","enum":%s},
                          "tradeDate":{"type":"string","format":"date","description":"비우면 오늘(한국 날짜)"},
                          "instrumentId":%s,
                          "currency":{"type":"string","description":"현금 거래의 통화. 종목 거래면 비운다"},
                          "atCurrentPrice":{"type":"boolean","description":"true면 unitPrice 대신 저장된 현재가로 적는다. 오늘 거래만"},
                          %s,
                          "depositShortfall":{"type":"boolean","description":"매수에 현금이 모자라면 모자란 만큼 입금을 함께 적는다. 사용자에게 먼저 묻는다"},
                          "portfolioId":{"type":"string","format":"uuid","description":"매수·입금한 만큼 바로 담을 가상 포트폴리오"},
                          "reductions":{"type":"array","description":"나눠 배정한 자산을 팔아 배정이 줄 때, 어느 배정에서 얼마를 줄일지","items":{
                            "type":"object","additionalProperties":false,"required":["allocationId","quantity"],"properties":{
                              "allocationId":%s,"quantity":{"type":"string"}}}}}}"""
                                .formatted(ToolSupport.REQUEST_KEY, ToolSupport.ID, entryTypes(), ToolSupport.ID,
                                        AMOUNTS, ToolSupport.ID),
                        this::recordTransaction),
                new Tool("update_transaction", "가상 거래 고치기", Effect.CHANGE, Set.of("transaction:write:own"), """
                        가상 계좌의 거래를 정정한다. 보내지 않은 항목은 그대로 둔다. 이전 내용은 이력으로 남는다. \
                        유형이나 종목을 바꾸려면 지우고 새로 적는다.""", """
                        {"type":"object","additionalProperties":false,"required":["entryId","version"],"properties":{
                          "entryId":%s,"version":%s,
                          "tradeDate":{"type":"string","format":"date"},
                          %s}}""".formatted(ToolSupport.ID, ToolSupport.VERSION, AMOUNTS),
                        this::updateTransaction),
                new Tool("delete_transaction", "가상 거래 지우기", Effect.CHANGE, Set.of("transaction:write:own"), """
                        가상 계좌의 거래를 지운다. 보유와 현금에서 빠진다. 먼저 어떤 거래인지 보여 주고 사용자에게 확인받는다.""", """
                        {"type":"object","additionalProperties":false,"required":["entryId","version"],"properties":{
                          "entryId":%s,"version":%s}}""".formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::deleteTransaction));
    }

    private static final String AMOUNTS = """
            "quantity":{"type":"string"},
            "unitPrice":{"type":"string","description":"상장 통화 단가"},
            "feeAmount":{"type":"string"},
            "taxAmount":{"type":"string"},
            "cashAmount":{"type":"string"},
            "affectsCash":{"type":"boolean","description":"매수·매도가 현금을 바꾸는지. 비우면 계좌 기본값"},
            "adjustmentTarget":{"type":"string"},
            "note":{"type":"string","description":"메모"}""";

    private static String entryTypes() {
        return List.of(EntryType.values()).stream()
                .map(type -> "\"" + type.name() + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    // --- 계좌 ---

    private ObjectNode listAccounts(UUID userId, JsonNode arguments) {
        AssetAccountStatus wanted = Arguments.of(arguments, "status").choice("status", AssetAccountStatus.class);
        AssetAccountStatus status = wanted == null ? AssetAccountStatus.ACTIVE : wanted;
        return scope.read(() -> {
            ObjectNode result = support.object();
            ArrayNode items = result.putArray("accounts");
            Map<UUID, List<AssetRow>> rows = status == AssetAccountStatus.ACTIVE
                    ? held(userId, null).stream().collect(Collectors.groupingBy(row -> row.account().id()))
                    : Map.of();
            for (AccountRow account : scope.accounts(userId, status)) {
                ObjectNode node = items.add(account(account)).get(items.size() - 1).asObject();
                if (status == AssetAccountStatus.ACTIVE) {
                    summary(node, summarize(rows.getOrDefault(account.id(), List.of())));
                }
            }
            return result;
        });
    }

    private ObjectNode createAccount(UUID userId, JsonNode arguments) {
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
                .map(item -> new Cash(ToolSupport.currency(item), item.requiredDecimal("amount")))
                .toList();
        List<Weight> weights = args.list("weights", "instrumentId", "currency", "weightPct").stream()
                .map(item -> new Weight(ToolSupport.key(item), item.requiredDecimal("weightPct")))
                .toList();
        String portfolioName = args.has("portfolioName") ? args.requiredText("portfolioName") : null;
        Created created = authoring.createAccount(
                userId,
                new NewAccount(
                        args.requiredText("name"), holdings, cash, byWeight ? args.requiredDecimal("totalKrw") : null,
                        weights, portfolioName, args.text("portfolioDescription")),
                ToolSupport.requestKey(args), support.hash(arguments));
        ObjectNode result = support.object();
        if (portfolioName != null) {
            // 다시 보낸 요청이면 그 사이 실물 자산이 담겼을 수 있다.
            result.put("portfolioId", scope.portfolio(userId, created.resourceId()).id().toString())
                    .put("url", support.url("/portfolios/" + created.resourceId()));
        } else {
            result.put("accountId", created.resourceId().toString())
                    .put("url", support.url("/accounts/" + created.resourceId()));
        }
        result.put("alreadyCreated", created.replayed());
        ToolSupport.priceNotice(result, created.mockPrices() ? PriceSource.MOCK : null, null, false);
        return result;
    }

    private ObjectNode updateAccount(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "accountId", "version", "name", "institutionLabel", "memo",
                "tradeAffectsCashDefault", "status");
        UUID accountId = scope.account(userId, args.requiredId("accountId")).id();
        int version = args.requiredInt("version");
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String field : List.of("name", "institutionLabel", "memo")) {
            if (args.has(field)) {
                changes.put(field, args.text(field));
            }
        }
        if (args.has("tradeAffectsCashDefault")) {
            changes.put("tradeAffectsCashDefault", args.bool("tradeAffectsCashDefault"));
        }
        if (args.has("status")) {
            changes.put("status", args.choice("status", AssetAccountStatus.class).name());
        }
        requireSomething(changes.isEmpty());
        return account(scope.write(userId, List.of(accountId), List.of(),
                () -> accounts.update(userId, accountId, version, changes)));
    }

    private ObjectNode deleteAccount(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "accountId", "version", "confirmName");
        AccountRow account = scope.account(userId, args.requiredId("accountId"));
        int version = args.requiredInt("version");
        ToolSupport.requireSameName(args, account.name());
        return scope.write(userId, List.of(account.id()), List.of(), () -> {
            accounts.delete(userId, account.id(), version);
            return support.object().put("deleted", true);
        });
    }

    private ObjectNode account(AccountRow account) {
        return support.object()
                .put("accountId", account.id().toString())
                .put("version", account.version())
                .put("name", account.name())
                .put("institutionLabel", account.institutionLabel())
                .put("memo", account.memo())
                .put("status", account.status().name())
                .put("tradeAffectsCashDefault", account.tradeAffectsCashDefault())
                .put("url", support.url("/accounts/" + account.id()));
    }

    // --- 자산 ---

    /** 활성 가상 계좌에 지금 있는 것만. 수량이 0인 항목은 화면처럼 뺀다. */
    private List<AssetRow> held(UUID userId, UUID accountId) {
        return assets.assets(userId, EVERYTHING).rows().stream()
                .filter(row -> row.account().kind() == AssetAccountKind.VIRTUAL)
                .filter(row -> accountId == null || accountId.equals(row.account().id()))
                .filter(row -> row.holding().quantity().signum() != 0)
                .toList();
    }

    private static Summary summarize(List<AssetRow> rows) {
        return AssetValuation.summarize(rows.stream().map(AssetRow::valuation).toList());
    }

    private static void summary(ObjectNode node, Summary summary) {
        node.put("totalValueKrw", ToolSupport.decimal(summary.totalValueKrw()))
                .put("knownValueKrw", ToolSupport.decimal(summary.knownValueKrw()))
                .put("calculationStatus", summary.status().name());
    }

    private ObjectNode listAssets(UUID userId, JsonNode arguments) {
        UUID accountId = Arguments.of(arguments, "accountId").id("accountId");
        Set<UUID> visible = new java.util.HashSet<>();
        List<AssetRow> rows = scope.read(() -> {
            if (accountId != null) {
                scope.account(userId, accountId);
            }
            scope.portfolios(userId).forEach(portfolio -> visible.add(portfolio.id()));
            return held(userId, accountId);
        });
        ObjectNode result = support.object();
        Summary total = summarize(rows);
        summary(result, total);
        boolean refreshed = false;
        for (UUID stale : rows.stream()
                .filter(row -> row.valuation().freshness() != Freshness.FRESH)
                .map(row -> row.account().id())
                .collect(Collectors.toSet())) {
            marketData.requestRefresh(userId, Scope.ACCOUNT, stale, TriggerSource.PAGE_OPEN);
            refreshed = true;
        }
        ToolSupport.priceNotice(result, total.priceSource(), total.freshness(), refreshed);
        ArrayNode items = result.putArray("assets");
        for (AssetRow row : rows) {
            ItemReturn returns = AssetQueryService.returnOf(List.of(row));
            ObjectNode node = items.addObject()
                    .put("assetSlotId", row.holding().assetSlotId().toString())
                    .put("accountId", row.account().id().toString())
                    .put("accountName", row.account().name())
                    .put("kind", row.holding().kind().name());
            if (row.holding().instrumentId() != null) {
                node.put("instrumentId", row.holding().instrumentId().toString())
                        .put("symbol", row.holding().symbol())
                        .put("name", row.holding().instrumentName());
            }
            node.put("currency", row.holding().currency())
                    .put("quantity", ToolSupport.decimal(row.holding().quantity()))
                    .put("averageCost", ToolSupport.decimal(returns.averageCost()))
                    .put("valueKrw", ToolSupport.decimal(row.valuation().valueKrw()))
                    .put("returnPct", ToolSupport.decimal(returns.returnPct()))
                    .put("unallocatedQuantity", ToolSupport.decimal(row.unallocatedQuantity()));
            ArrayNode allocations = node.putArray("allocations");
            row.allocations().stream()
                    .filter(allocation -> visible.contains(allocation.portfolioId()))
                    .forEach(allocation -> allocations.addObject()
                            .put("allocationId", allocation.allocationId().toString())
                            .put("portfolioId", allocation.portfolioId().toString())
                            .put("portfolioName", allocation.portfolioName())
                            .put("whole", allocation.quantity() == null)
                            .put("quantity", ToolSupport.decimal(allocation.quantity() == null
                                    ? row.holding().quantity() : allocation.quantity())));
        }
        return result;
    }

    // --- 거래 ---

    private ObjectNode listTransactions(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(
                arguments, "accountId", "instrumentId", "entryType", "from", "to", "limit", "cursor");
        UUID accountId = args.requiredId("accountId");
        EntryFilter filter = new EntryFilter(
                accountId, args.id("instrumentId"), args.choice("entryType", EntryType.class), args.date("from"),
                args.date("to"));
        int limit = ToolSupport.limit(args);
        EntryPosition after = args.has("cursor") ? position(ToolSupport.cursorParts(args, 3)) : null;
        List<EntryRow> rows = scope.read(() -> {
            scope.account(userId, accountId);
            return ledger.list(userId, filter, after, limit + 1);
        });
        List<EntryRow> page = rows.subList(0, Math.min(limit, rows.size()));
        ObjectNode result = support.object();
        ArrayNode items = result.putArray("transactions");
        Map<UUID, InstrumentRow> instruments = ledger.instrumentsOf(page);
        page.forEach(entry -> items.add(entry(entry, instruments)));
        if (rows.size() > limit) {
            EntryRow last = page.getLast();
            result.put("nextCursor",
                    ToolSupport.cursor(last.line().tradeDate(), last.createdAt(), last.entryId()));
        }
        return result;
    }

    private static EntryPosition position(String[] parts) {
        try {
            return new EntryPosition(LocalDate.parse(parts[0]), Instant.parse(parts[1]), UUID.fromString(parts[2]));
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw ToolSupport.badCursor();
        }
    }

    private ObjectNode recordTransaction(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "requestKey", "accountId", "entryType", "tradeDate", "instrumentId",
                "currency", "atCurrentPrice", "quantity", "unitPrice", "feeAmount", "taxAmount", "cashAmount",
                "affectsCash", "adjustmentTarget", "note", "depositShortfall", "portfolioId", "reductions");
        args.requiredText("entryType");
        EntryType type = args.choice("entryType", EntryType.class);
        String requestKey = ToolSupport.requestKey(args);
        UUID accountId = scope.account(userId, args.requiredId("accountId")).id();
        UUID portfolioId = args.has("portfolioId") ? scope.portfolio(userId, args.requiredId("portfolioId")).id() : null;
        UUID instrumentId = args.id("instrumentId");
        InstrumentRow instrument = instrumentId == null ? null : authoring.requireInstrument(instrumentId);
        LocalDate today = LocalDate.now(clock.withZone(SERVICE_ZONE));
        LocalDate tradeDate = args.has("tradeDate") ? args.date("tradeDate") : today;
        boolean current = Boolean.TRUE.equals(args.bool("atCurrentPrice"));
        if (current && (args.has("unitPrice") || instrument == null || !type.quantityRequired()
                || !tradeDate.equals(today))) {
            throw Arguments.invalid("atCurrentPrice", "오늘 날짜의 종목 거래에서 unitPrice 없이만 쓸 수 있습니다.");
        }
        List<Reduction> reductions = args.list("reductions", "allocationId", "quantity").stream()
                .map(item -> new Reduction(item.requiredId("allocationId"), item.requiredDecimal("quantity")))
                .toList();
        String currency = args.has("currency") ? ToolSupport.currency(args)
                : instrument == null ? null : instrument.currency();
        String note = args.has("note") && !args.text("note").isBlank()
                ? AiAuthoringService.NOTE + " · " + args.text("note").strip()
                : type == EntryType.ADJUSTMENT ? null : AiAuthoringService.NOTE;

        boolean[] mock = {false};
        Idempotency.Outcome outcome = authoring.requestingPrices(userId, () -> scope.write(
                userId, List.of(accountId), portfolioId == null ? List.of() : List.of(portfolioId),
                () -> idempotency.once(
                        userId, "MCP", "record_transaction", requestKey, support.hash(arguments), () -> {
                            BigDecimal unitPrice = args.decimal("unitPrice");
                            if (current) {
                                Quote quote = authoring.currentPrice(instrumentId);
                                unitPrice = quote.value();
                                mock[0] = quote.source() != PriceSource.LIVE;
                            }
                            LedgerLine line = new LedgerLine(
                                    type, tradeDate, instrumentId, currency, args.decimal("quantity"), unitPrice,
                                    args.decimal("feeAmount"), args.decimal("taxAmount"), args.decimal("cashAmount"),
                                    false, args.decimal("adjustmentTarget"), note);
                            return ledger.record(
                                            userId, new TransactionInput(accountId, line, args.bool("affectsCash")),
                                            Boolean.TRUE.equals(args.bool("depositShortfall")), reductions,
                                            portfolioId == null
                                                    ? null : new Destination(portfolioId, null, null, false))
                                    .entry().entryId();
                        })));
        ObjectNode result = entry(ledger.get(userId, outcome.resourceId())).put("alreadyCreated", outcome.replayed());
        ToolSupport.priceNotice(result, mock[0] ? PriceSource.MOCK : null, null, false);
        return result;
    }

    private ObjectNode updateTransaction(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "entryId", "version", "tradeDate", "quantity", "unitPrice",
                "feeAmount", "taxAmount", "cashAmount", "affectsCash", "adjustmentTarget", "note");
        // 저장은 version이 지금 버전일 때만 되므로, 그대로 두는 값은 여기서 읽은 것과 같다.
        EntryRow entry = scope.entry(userId, args.requiredId("entryId"));
        int version = args.requiredInt("version");
        LedgerLine before = entry.line();
        LedgerLine line = new LedgerLine(
                before.type(), args.has("tradeDate") ? args.date("tradeDate") : before.tradeDate(),
                before.instrumentId(), before.currency(), changed(args, "quantity", before.quantity()),
                changed(args, "unitPrice", before.unitPrice()), changed(args, "feeAmount", before.feeAmount()),
                changed(args, "taxAmount", before.taxAmount()), changed(args, "cashAmount", before.cashAmount()), false,
                changed(args, "adjustmentTarget", before.adjustmentTarget()),
                args.has("note") ? args.text("note") : before.note());
        boolean affectsCash = args.has("affectsCash") ? args.bool("affectsCash") : before.affectsCash();
        return entry(scope.write(userId, List.of(entry.accountId()), List.of(),
                () -> ledger.correct(
                        userId, entry.entryId(), version, new TransactionInput(entry.accountId(), line, affectsCash)))
                .entry());
    }

    private static BigDecimal changed(Arguments args, String name, BigDecimal current) {
        return args.has(name) ? args.decimal(name) : current;
    }

    private ObjectNode deleteTransaction(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "entryId", "version");
        EntryRow entry = scope.entry(userId, args.requiredId("entryId"));
        int version = args.requiredInt("version");
        return scope.write(userId, List.of(entry.accountId()), List.of(), () -> {
            ledger.delete(userId, entry.entryId(), version);
            return support.object().put("deleted", true);
        });
    }

    private ObjectNode entry(EntryRow entry) {
        return entry(entry, ledger.instrumentsOf(List.of(entry)));
    }

    private ObjectNode entry(EntryRow entry, Map<UUID, InstrumentRow> instruments) {
        LedgerLine line = entry.line();
        ObjectNode node = support.object()
                .put("entryId", entry.entryId().toString())
                .put("version", entry.version())
                .put("accountId", entry.accountId().toString())
                .put("entryType", line.type().name())
                .put("tradeDate", line.tradeDate().toString());
        InstrumentRow instrument = line.instrumentId() == null ? null : instruments.get(line.instrumentId());
        if (instrument != null) {
            node.put("instrumentId", instrument.id().toString())
                    .put("symbol", instrument.symbol())
                    .put("name", instrument.name());
        }
        return node.put("currency", line.currency())
                .put("quantity", ToolSupport.decimal(line.quantity()))
                .put("unitPrice", ToolSupport.decimal(line.unitPrice()))
                .put("feeAmount", ToolSupport.decimal(line.feeAmount()))
                .put("taxAmount", ToolSupport.decimal(line.taxAmount()))
                .put("cashAmount", ToolSupport.decimal(line.cashAmount()))
                .put("affectsCash", line.affectsCash())
                .put("adjustmentTarget", ToolSupport.decimal(line.adjustmentTarget()))
                .put("note", line.note());
    }

    static void requireSomething(boolean nothing) {
        if (nothing) {
            throw Arguments.invalid("arguments", "바꿀 항목을 하나 이상 보내 주세요.");
        }
    }
}
