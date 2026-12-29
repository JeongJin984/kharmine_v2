package com.kharmine.mcp.tools;

import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.marketdata.MarketDataRequestService;
import com.kharmine.common.application.marketdata.MarketDataRequestService.Scope;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PlanService.DraftInput;
import com.kharmine.common.application.portfolio.PlanService.DraftView;
import com.kharmine.common.application.portfolio.PortfolioDeletionService;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.PortfolioEvaluator.Evaluation;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioService.AllocationView;
import com.kharmine.common.application.portfolio.PortfolioService.ItemLabel;
import com.kharmine.common.application.portfolio.PortfolioService.PortfolioView;
import com.kharmine.common.application.portfolio.PortfolioService.SlotShare;
import com.kharmine.common.application.portfolio.PortfolioStore.AllocationRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.SlotRow;
import com.kharmine.common.domain.portfolio.PlanTargets;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.PortfolioReturns;
import com.kharmine.common.domain.portfolio.PortfolioValuation;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.mcp.authoring.AiAuthoringService;
import com.kharmine.mcp.authoring.AiAuthoringService.Created;
import com.kharmine.mcp.scope.VirtualScope;
import com.kharmine.mcp.tools.Tool.Effect;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 가상 포트폴리오, 자산 배정, 계획 초안. 계획 발행은 없다. */
@Component
class PortfolioTools implements Tool.Group {

    private static final Set<String> READ = Set.of("portfolio:read:own");
    private static final Set<String> WRITE = Set.of("portfolio:write:own");

    private final VirtualScope scope;
    private final PortfolioService portfolios;
    private final PortfolioDeletionService deletions;
    private final PlanService plans;
    private final MarketDataRequestService marketData;
    private final AiAuthoringService authoring;
    private final ToolSupport support;

    PortfolioTools(
            VirtualScope scope, PortfolioService portfolios, PortfolioDeletionService deletions, PlanService plans,
            MarketDataRequestService marketData, AiAuthoringService authoring, ToolSupport support) {
        this.scope = scope;
        this.portfolios = portfolios;
        this.deletions = deletions;
        this.plans = plans;
        this.marketData = marketData;
        this.authoring = authoring;
        this.support = support;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("list_portfolios", "포트폴리오 목록", Effect.READ, READ, """
                        가상 포트폴리오와 아직 자산을 담은 적이 없는 포트폴리오를 평가액·수익률과 함께 본다. 실물 포트폴리오는 나오지 않는다.""", """
                        {"type":"object","additionalProperties":false,"properties":{}}""",
                        this::list),
                new Tool("get_portfolio", "포트폴리오 보기", Effect.READ, READ, """
                        포트폴리오 하나의 평가액, 항목별 현재 비중·목표 비중·이탈(%p)·수익률과, 담긴 자산의 배정을 본다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId"],"properties":{
                          "portfolioId":%s}}""".formatted(ToolSupport.ID),
                        this::get),
                new Tool("create_portfolio", "빈 포트폴리오 만들기", Effect.ADD, WRITE, """
                        자산을 담지 않은 새 포트폴리오를 만든다. 가상 자산까지 함께 만들려면 create_virtual_account를 쓴다.""", """
                        {"type":"object","additionalProperties":false,"required":["requestKey","name"],"properties":{
                          "requestKey":%s,
                          "name":{"type":"string","minLength":1},
                          "description":{"type":"string"}}}""".formatted(ToolSupport.REQUEST_KEY),
                        this::create),
                new Tool("update_portfolio", "포트폴리오 고치기", Effect.CHANGE, WRITE, """
                        포트폴리오의 이름이나 설명을 바꾼다. 보내지 않은 항목은 그대로 둔다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId","version"],"properties":{
                          "portfolioId":%s,"version":%s,
                          "name":{"type":"string","minLength":1},
                          "description":{"type":"string"}}}""".formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::update),
                new Tool("archive_portfolio", "포트폴리오 보관", Effect.CHANGE, WRITE, """
                        포트폴리오를 읽기 전용으로 보관한다. 계획·평가·리포트 기록은 남는다. 담긴 자산의 배정이 모두 끝나고 되돌릴 수 \
                        없으므로, 먼저 이름을 보여 주고 사용자에게 확인받는다. 계좌와 거래는 그대로 남는다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId","version","confirmName"],
                         "properties":{
                          "portfolioId":%s,"version":%s,
                          "confirmName":{"type":"string","description":"보관할 포트폴리오의 지금 이름을 그대로"}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::archive),
                new Tool("delete_portfolio", "포트폴리오 삭제", Effect.CHANGE, WRITE, """
                        포트폴리오를 지운다. 계획(투자 논리), 배정, 평가 이력, 점검 기록, 추가 리포트가 함께 사라지고 되돌릴 수 없다. \
                        먼저 이름과 함께 지워지는 것을 보여 주고 사용자에게 확인받는다. 계좌와 거래는 그대로 남는다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId","version","confirmName"],
                         "properties":{
                          "portfolioId":%s,"version":%s,
                          "confirmName":{"type":"string","description":"지울 포트폴리오의 지금 이름을 그대로"}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::delete),
                new Tool("allocate_assets", "자산 담기", Effect.ADD, WRITE, """
                        list_assets로 찾은 가상 자산을 포트폴리오에 담는다. quantity를 비우면 전량이다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId","assets"],"properties":{
                          "portfolioId":%s,
                          "assets":{"type":"array","minItems":1,"items":{
                            "type":"object","additionalProperties":false,"required":["assetSlotId"],"properties":{
                              "assetSlotId":%s,"quantity":{"type":"string"}}}}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.ID),
                        this::allocate),
                new Tool("change_allocation", "담은 자산 바꾸기", Effect.CHANGE, WRITE, """
                        담은 수량을 바꾸거나(quantity 또는 whole) 다른 가상 포트폴리오로 옮긴다(toPortfolioId). 셋 중 하나만 쓴다. \
                        계좌의 보유 수량은 바뀌지 않는다. 사고파는 것은 record_transaction으로 적는다.""", """
                        {"type":"object","additionalProperties":false,"required":["allocationId","version"],"properties":{
                          "allocationId":%s,"version":%s,
                          "quantity":{"type":"string"},
                          "whole":{"type":"boolean","description":"true면 전량"},
                          "toPortfolioId":%s}}""".formatted(ToolSupport.ID, ToolSupport.VERSION, ToolSupport.ID),
                        this::change),
                new Tool("remove_allocation", "자산 빼기", Effect.CHANGE, WRITE, """
                        포트폴리오에서 자산을 뺀다. 계좌의 자산은 그대로 남아 미배정이 된다.""", """
                        {"type":"object","additionalProperties":false,"required":["allocationId","version"],"properties":{
                          "allocationId":%s,"version":%s}}""".formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::remove),
                new Tool("get_portfolio_plan", "계획 보기", Effect.READ, READ, """
                        발행된 계획의 버전과, 지금 작성 중인 초안(제목·요약·투자 논리·목표 비중)을 본다. \
                        save_plan_draft를 부르기 전에 draftVersion을 얻는다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId"],"properties":{
                          "portfolioId":%s}}""".formatted(ToolSupport.ID),
                        this::getPlan),
                new Tool("save_plan_draft", "계획 초안 저장", Effect.CHANGE, WRITE, """
                        계획 초안(목표 비중·투자 논리)을 저장한다. 보내지 않은 항목은 그대로 두고, targets를 보내면 목록 전체를 바꾼다. \
                        발행되지 않으며, 사용자가 화면에서 확인하고 직접 발행한다.""", """
                        {"type":"object","additionalProperties":false,"required":["portfolioId","draftVersion"],"properties":{
                          "portfolioId":%s,
                          "draftVersion":{"type":"integer","description":"마지막으로 읽은 초안 버전. 그 사이 바뀌었으면 저장하지 않는다"},
                          "targets":{"type":"array","description":"발행하려면 합계가 정확히 100이어야 한다","items":{
                            "type":"object","additionalProperties":false,"required":["targetWeightPct"],"properties":{
                              "instrumentId":%s,
                              "currency":{"type":"string","description":"현금이면 instrumentId 대신 통화"},
                              "targetWeightPct":{"type":"string"},
                              "tolerancePp":{"type":"string","description":"허용 이탈폭(%%p). 비우면 기본값"}}}},
                          "defaultTolerancePp":{"type":"string"},
                          "reportTitle":{"type":"string","maxLength":120},
                          "reportSummary":{"type":"string","maxLength":300},
                          "thesisMarkdown":{"type":"string","maxLength":50000,"description":"투자 논리 본문(Markdown)"},
                          "changeReason":{"type":"string","maxLength":500}}}"""
                                .formatted(ToolSupport.ID, ToolSupport.ID),
                        this::savePlanDraft));
    }

    // --- 읽기 ---

    private ObjectNode list(UUID userId, JsonNode arguments) {
        Arguments.of(arguments);
        return scope.read(() -> {
            ObjectNode result = support.object();
            ArrayNode items = result.putArray("portfolios");
            for (PortfolioRow row : scope.portfolios(userId)) {
                items.add(summary(portfolios.get(userId, row.id())));
            }
            return result;
        });
    }

    private ObjectNode get(UUID userId, JsonNode arguments) {
        return detail(userId, Arguments.of(arguments, "portfolioId").requiredId("portfolioId"));
    }

    private ObjectNode summary(PortfolioView view) {
        PortfolioRow portfolio = view.portfolio();
        Evaluation evaluation = view.evaluation();
        PortfolioReturns.Result returns = PortfolioEvaluator.returnsOf(evaluation.holdings());
        PortfolioValuation.Result result = evaluation.result();
        ObjectNode node = support.object()
                .put("portfolioId", portfolio.id().toString())
                .put("version", portfolio.version())
                .put("name", portfolio.name())
                .put("description", portfolio.description())
                .put("status", portfolio.status().name())
                .put("holdsAssets", !view.accountKinds().isEmpty())
                .put("publishedPlanVersion", evaluation.plan() == null ? null : evaluation.plan().versionNo())
                .put("totalValueKrw", ToolSupport.decimal(result.totalValueKrw()))
                .put("knownValueKrw", ToolSupport.decimal(result.knownValueKrw()))
                .put("calculationStatus", result.status().name())
                .put("profitKrw", ToolSupport.decimal(returns.profitKrw()))
                .put("returnPct", ToolSupport.decimal(returns.returnPct()))
                .put("valuedAt", evaluation.valuationAt().toString())
                .put("url", support.url("/portfolios/" + portfolio.id()));
        ToolSupport.priceNotice(node, result.priceSource(), result.freshness(), false);
        return node;
    }

    private ObjectNode detail(UUID userId, UUID portfolioId) {
        record Seen(PortfolioView view, List<AllocationView> allocations) {
        }

        Seen seen = scope.read(() -> {
            scope.portfolio(userId, portfolioId);
            return new Seen(
                    portfolios.get(userId, portfolioId), portfolios.allocations(userId, portfolioId, true));
        });
        Evaluation evaluation = seen.view().evaluation();
        PortfolioValuation.Result valuation = evaluation.result();
        ObjectNode result = summary(seen.view());
        if (valuation.freshness() != null && valuation.freshness() != Freshness.FRESH) {
            marketData.requestRefresh(userId, Scope.PORTFOLIO, portfolioId, TriggerSource.PAGE_OPEN);
            ToolSupport.priceNotice(result, valuation.priceSource(), valuation.freshness(), true);
        }

        PortfolioReturns.Result returns = PortfolioEvaluator.returnsOf(evaluation.holdings());
        Map<TargetKey, BigDecimal> quantities = PortfolioEvaluator.quantitiesOf(evaluation.holdings());
        ArrayNode items = result.putArray("items");
        for (PortfolioValuation.Item item : valuation.items()) {
            PortfolioReturns.ItemReturn itemReturn = returns.items().get(item.key());
            items.add(label(item.key(), seen.view().labels().get(item.key())))
                    .get(items.size() - 1).asObject()
                    .put("quantity", ToolSupport.decimal(quantities.get(item.key())))
                    .put("averageCost", itemReturn == null ? null : ToolSupport.decimal(itemReturn.averageCost()))
                    .put("valueKrw", ToolSupport.decimal(item.valueKrw()))
                    .put("returnPct", itemReturn == null ? null : ToolSupport.decimal(itemReturn.returnPct()))
                    .put("currentWeightPct", ToolSupport.decimal(item.currentWeightPct()))
                    .put("targetWeightPct", ToolSupport.decimal(item.targetWeightPct()))
                    .put("driftPp", ToolSupport.decimal(item.driftPp()))
                    .put("tolerancePp", ToolSupport.decimal(item.tolerancePp()))
                    .put("driftState", ToolSupport.text(item.state()));
        }

        Map<UUID, BigDecimal> held = new HashMap<>();
        evaluation.holdings().forEach(value -> held.put(value.holding().allocationId(), value.holding().quantity()));
        ArrayNode allocations = result.putArray("allocations");
        for (AllocationView view : seen.allocations()) {
            AllocationRow row = view.allocation();
            allocations.add(label(view.label().key(), view.label()))
                    .get(allocations.size() - 1).asObject()
                    .put("allocationId", row.id().toString())
                    .put("version", row.version())
                    .put("assetSlotId", row.assetSlotId().toString())
                    .put("accountId", view.slot().accountId().toString())
                    .put("accountName", view.accountName())
                    .put("whole", row.quantity() == null)
                    .put("quantity", ToolSupport.decimal(row.quantity() == null ? held.get(row.id()) : row.quantity()));
        }
        return result;
    }

    private ObjectNode label(TargetKey key, ItemLabel label) {
        ObjectNode node = support.object();
        if (key.instrumentId() == null) {
            return node.put("currency", key.currency());
        }
        node.put("instrumentId", key.instrumentId().toString());
        if (label != null) {
            node.put("symbol", label.symbol()).put("name", label.name());
        }
        return node;
    }

    // --- 포트폴리오 쓰기 ---

    private ObjectNode create(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "requestKey", "name", "description");
        Created created = authoring.createPortfolio(
                userId, args.requiredText("name"), args.text("description"), ToolSupport.requestKey(args),
                support.hash(arguments));
        // 다시 보낸 요청이면 그 사이 실물 자산이 담겼을 수 있으므로 범위를 확인하며 읽는다.
        return detail(userId, created.resourceId()).put("alreadyCreated", created.replayed());
    }

    private ObjectNode update(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "version", "name", "description");
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String field : List.of("name", "description")) {
            if (args.has(field)) {
                changes.put(field, args.text(field));
            }
        }
        AccountTools.requireSomething(changes.isEmpty());
        return change(userId, args, changes);
    }

    private ObjectNode archive(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "version", "confirmName");
        ToolSupport.requireSameName(args, scope.portfolio(userId, args.requiredId("portfolioId")).name());
        return change(userId, args, Map.of("status", "ARCHIVED"));
    }

    private ObjectNode delete(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "version", "confirmName");
        PortfolioRow portfolio = scope.portfolio(userId, args.requiredId("portfolioId"));
        ToolSupport.requireSameName(args, portfolio.name());
        int version = args.requiredInt("version");
        return scope.write(userId, List.of(), List.of(portfolio.id()), () -> {
            deletions.delete(userId, portfolio.id(), version, args.requiredText("confirmName"));
            return support.object().put("deleted", true);
        });
    }

    private ObjectNode change(UUID userId, Arguments args, Map<String, Object> changes) {
        UUID portfolioId = scope.portfolio(userId, args.requiredId("portfolioId")).id();
        int version = args.requiredInt("version");
        scope.write(userId, List.of(), List.of(portfolioId),
                () -> portfolios.update(userId, portfolioId, version, changes));
        return detail(userId, portfolioId);
    }

    // --- 배정 ---

    private ObjectNode allocate(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "assets");
        UUID portfolioId = scope.portfolio(userId, args.requiredId("portfolioId")).id();
        List<SlotShare> shares = new ArrayList<>();
        List<UUID> accountIds = new ArrayList<>();
        for (Arguments item : args.list("assets", "assetSlotId", "quantity")) {
            SlotRow slot = scope.slot(userId, item.requiredId("assetSlotId"));
            accountIds.add(slot.accountId());
            shares.add(new SlotShare(slot.id(), item.decimal("quantity")));
        }
        scope.write(userId, accountIds, List.of(portfolioId), () -> portfolios.allocate(userId, portfolioId, shares));
        return detail(userId, portfolioId);
    }

    private ObjectNode change(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "allocationId", "version", "quantity", "whole", "toPortfolioId");
        AllocationRow allocation = scope.allocation(userId, args.requiredId("allocationId"));
        int version = args.requiredInt("version");
        boolean whole = Boolean.TRUE.equals(args.bool("whole"));
        BigDecimal quantity = args.decimal("quantity");
        UUID target = args.has("toPortfolioId")
                ? scope.portfolio(userId, args.requiredId("toPortfolioId")).id() : null;
        if ((whole ? 1 : 0) + (quantity != null ? 1 : 0) + (target != null ? 1 : 0) != 1) {
            throw Arguments.invalid("quantity", "quantity, whole, toPortfolioId 중 하나만 써 주세요.");
        }
        UUID accountId = scope.slot(userId, allocation.assetSlotId()).accountId();
        List<UUID> touched = target == null
                ? List.of(allocation.portfolioId()) : List.of(allocation.portfolioId(), target);
        scope.write(userId, List.of(accountId), touched, () -> target == null
                ? portfolios.resize(userId, allocation.id(), version, quantity)
                : portfolios.move(userId, allocation.id(), version, target));
        return detail(userId, target == null ? allocation.portfolioId() : target);
    }

    private ObjectNode remove(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "allocationId", "version");
        AllocationRow allocation = scope.allocation(userId, args.requiredId("allocationId"));
        int version = args.requiredInt("version");
        UUID accountId = scope.slot(userId, allocation.assetSlotId()).accountId();
        scope.write(userId, List.of(accountId), List.of(allocation.portfolioId()), () -> {
            portfolios.end(userId, allocation.id(), version);
            return null;
        });
        return detail(userId, allocation.portfolioId());
    }

    // --- 계획 초안 ---

    private ObjectNode getPlan(UUID userId, JsonNode arguments) {
        UUID portfolioId = Arguments.of(arguments, "portfolioId").requiredId("portfolioId");
        return scope.read(() -> {
            PortfolioRow portfolio = scope.portfolio(userId, portfolioId);
            ObjectNode result = support.object()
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
                    .put("defaultTolerancePp", ToolSupport.decimal(draft.draft().defaultTolerancePp()));
            ArrayNode targets = node.putArray("targets");
            for (Target target : draft.targets()) {
                targets.add(label(target.key(), draft.labels().get(target.key())))
                        .get(targets.size() - 1).asObject()
                        .put("targetWeightPct", ToolSupport.decimal(target.weightPct()))
                        .put("tolerancePp", ToolSupport.decimal(target.tolerancePp()));
            }
            return result;
        });
    }

    private ObjectNode savePlanDraft(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "draftVersion", "targets", "defaultTolerancePp",
                "reportTitle", "reportSummary", "thesisMarkdown", "changeReason");
        UUID portfolioId = scope.portfolio(userId, args.requiredId("portfolioId")).id();
        int version = args.requiredInt("draftVersion");
        List<Target> targets = new ArrayList<>();
        for (Arguments item : args.list("targets", "instrumentId", "currency", "targetWeightPct", "tolerancePp")) {
            targets.add(new Target(
                    ToolSupport.key(item), item.requiredDecimal("targetWeightPct"), item.decimal("tolerancePp")));
        }
        DraftView saved = scope.write(userId, List.of(), List.of(portfolioId), () -> {
            // 저장은 draftVersion이 지금 버전일 때만 되므로, 그대로 두는 값은 여기서 읽은 것과 같다.
            DraftView current = plans.draft(userId, portfolioId);
            return plans.saveDraft(userId, portfolioId, version, new DraftInput(
                    null,
                    args.has("targets") ? targets : current.targets(),
                    args.has("defaultTolerancePp")
                            ? args.decimal("defaultTolerancePp") : current.draft().defaultTolerancePp(),
                    args.has("reportTitle") ? args.text("reportTitle") : current.draft().reportTitle(),
                    args.has("reportSummary") ? args.text("reportSummary") : current.draft().reportSummary(),
                    args.has("thesisMarkdown") ? args.text("thesisMarkdown") : current.draft().thesisMarkdown(),
                    args.has("changeReason") ? args.text("changeReason") : current.draft().changeReason()), true);
        });
        return support.object()
                .put("draftVersion", saved.draft().version())
                .put("targetWeightSum", ToolSupport.decimal(saved.targetWeightSum()))
                .put("weightSumIs100", saved.targetWeightSum().compareTo(PlanTargets.HUNDRED) == 0)
                .put("published", false)
                .put("reviewUrl", support.url("/portfolios/" + portfolioId + "/plan"));
    }
}
