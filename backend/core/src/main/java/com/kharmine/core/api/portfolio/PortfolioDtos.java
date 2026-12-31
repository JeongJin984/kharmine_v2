package com.kharmine.core.api.portfolio;

import com.kharmine.common.application.portfolio.PlanService.DraftView;
import com.kharmine.common.application.portfolio.PlanService.PlanDetail;
import com.kharmine.common.application.portfolio.PlanService.ReportView;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.PortfolioEvaluator.Evaluation;
import com.kharmine.common.application.portfolio.PortfolioEvaluator.HoldingValue;
import com.kharmine.common.application.portfolio.PortfolioHistoryService.SnapshotDetail;
import com.kharmine.common.application.portfolio.PortfolioService.AllocationView;
import com.kharmine.common.application.portfolio.PortfolioService.ItemLabel;
import com.kharmine.common.application.portfolio.PortfolioService.PortfolioView;
import com.kharmine.common.application.portfolio.PortfolioService.ShareChange;
import com.kharmine.common.application.portfolio.PortfolioStore.AllocationRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioStatus;
import com.kharmine.common.application.portfolio.PortfolioStore.ReviewRow;
import com.kharmine.common.application.portfolio.SnapshotStore.SnapshotRow;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.PortfolioReturns;
import com.kharmine.common.domain.portfolio.PortfolioValuation.DriftState;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Item;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Result;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.report.ReportRules.OutlineEntry;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.core.api.ApiSupport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 포트폴리오 API의 요청·응답 형태 (REST_API 2.3). 금액·비중은 Decimal 문자열이고, 값이 없으면 null이다(0으로 바꾸지 않는다).
 * 여기서는 계산하지 않는다. 유스케이스가 돌려준 값을 옮겨 담기만 한다.
 */
final class PortfolioDtos {

    private PortfolioDtos() {
    }

    // --- 요청 ---

    record CreateRequest(String name, String description) {
    }

    /** quantity가 없으면 전량. */
    record ShareRequest(String assetSlotId, String quantity) {
    }

    /** assetSlotIds는 전량, shares는 자산마다 수량을 정한다. 둘을 함께 보낼 수 있다. */
    record AllocateRequest(List<String> assetSlotIds, List<ShareRequest> shares) {
    }

    /** 셋 중 하나만: portfolioId(이동), quantity(수량 변경), whole=true(전량으로 변경). */
    record ChangeAllocationRequest(String portfolioId, String quantity, Boolean whole) {
    }

    /** quantity: 바꾼 뒤 이 포트폴리오의 몫. 0이면 모두 줄인다. */
    record SharePreviewRequest(String assetSlotId, String quantity) {
    }

    /** 저장하지 않는다. decrease는 매도·출금할 수량, shortfall은 더 사거나 입금해야 하는 수량이다. */
    record SharePreviewResponse(
            UUID allocationId, boolean whole, String currentQuantity, String heldQuantity, String unallocatedQuantity,
            String increase, String decrease, String shortfall) {

        static SharePreviewResponse of(ShareChange change) {
            return new SharePreviewResponse(
                    change.allocationId(), change.whole(), ApiSupport.decimal(change.current()),
                    ApiSupport.decimal(change.held()), ApiSupport.decimal(change.unallocated()),
                    ApiSupport.decimal(change.increase()), ApiSupport.decimal(change.decrease()),
                    ApiSupport.decimal(change.shortfall()));
        }
    }

    record TargetRequest(String key, String targetWeightPct, String tolerancePp) {
    }

    record DraftRequest(
            Integer basePlanVersionNumber,
            List<TargetRequest> targets,
            String defaultTolerancePp,
            String reportTitle,
            String reportSummary,
            String thesisMarkdown,
            String changeReason) {
    }

    record ReviewRequest(
            Integer planVersionNumber,
            String decision,
            String supportingEvidenceMarkdown,
            String opposingEvidenceMarkdown,
            Instant nextCheckAt,
            String correctionOfReviewId) {
    }

    // --- 응답 ---

    record ValuationResponse(
            Instant valuationAt,
            String totalValueKrw,
            String knownValueKrw,
            CalculationStatus calculationStatus,
            Freshness freshness,
            PriceSource priceSource,
            Instant priceAsOfMin,
            Instant priceAsOfMax,
            List<UUID> unknownAssetSlotIds,
            List<UUID> excludedAssetSlotIds,
            int outOfBandCount,
            UUID snapshotId,
            boolean recalculationPending,
            String profitKrw,
            String returnPct,
            int returnExcludedCount) {

        static ValuationResponse of(PortfolioView view) {
            Evaluation evaluation = view.evaluation();
            Result result = evaluation.result();
            PortfolioReturns.Result returns = PortfolioEvaluator.returnsOf(evaluation.holdings());
            int outOfBand = (int) result.items().stream().filter(i -> i.state() == DriftState.OUT_OF_BAND).count();
            return new ValuationResponse(
                    evaluation.valuationAt(), ApiSupport.decimal(result.totalValueKrw()),
                    ApiSupport.decimal(result.knownValueKrw()), result.status(), result.freshness(),
                    result.priceSource(), evaluation.priceAsOfMin(), evaluation.priceAsOfMax(),
                    result.unknownAssetSlotIds(), result.excludedAssetSlotIds(), outOfBand, view.snapshotId(),
                    view.recalculationPending(), ApiSupport.decimal(returns.profitKrw()),
                    ApiSupport.decimal(returns.returnPct()), returns.excludedCount());
        }
    }

    record PlanSummary(
            int versionNumber,
            Instant effectiveFrom,
            String title,
            String summary,
            int readingMinutes,
            String changeReason,
            String defaultTolerancePp) {

        static PlanSummary of(PlanVersionRow plan) {
            return plan == null
                    ? null
                    : new PlanSummary(
                            plan.versionNo(), plan.effectiveFrom(), plan.reportTitle(), plan.reportSummary(),
                            plan.readingMinutes(), plan.changeReason(), ApiSupport.decimal(plan.defaultTolerancePp()));
        }
    }

    /** 담긴 자산의 계좌 구분. MIXED는 이 규칙이 생기기 전에 섞인 포트폴리오다. */
    enum PortfolioKind {
        REAL,
        VIRTUAL,
        MIXED;

        static PortfolioKind of(Set<AssetAccountKind> kinds) {
            return kinds.isEmpty() ? null : kinds.size() > 1 ? MIXED : valueOf(kinds.iterator().next().name());
        }
    }

    record PortfolioResponse(
            UUID portfolioId,
            String name,
            String description,
            String baseCurrency,
            PortfolioStatus status,
            PortfolioKind kind,
            Instant createdAt,
            int version,
            PlanSummary currentPlan,
            ValuationResponse valuation) {

        static PortfolioResponse of(PortfolioView view) {
            PortfolioRow portfolio = view.portfolio();
            return new PortfolioResponse(
                    portfolio.id(), portfolio.name(), portfolio.description(), "KRW", portfolio.status(),
                    PortfolioKind.of(view.accountKinds()),
                    portfolio.createdAt(), portfolio.version(), PlanSummary.of(view.evaluation().plan()),
                    ValuationResponse.of(view));
        }
    }

    /**
     * 목표·평가 항목 하나. 같은 종목은 계좌 구분 없이 합친 값이다. averageCost는 이 포트폴리오에 담은 단가(상장 통화),
     * returnPct는 그 단가 대비 수익률이다. 현금이거나 알 수 없으면 null이고, 과거 스냅샷에는 없다.
     * quantity는 이 포트폴리오에 담은 수량의 합이다. 과거 스냅샷에는 없다.
     */
    record ItemResponse(
            String key,
            SlotKind kind,
            UUID instrumentId,
            String symbol,
            String name,
            String market,
            String currency,
            String quantity,
            String valueKrw,
            String targetWeightPct,
            String currentWeightPct,
            String driftPp,
            String tolerancePp,
            DriftState driftState,
            String averageCost,
            String price,
            String returnPct) {

        static ItemResponse of(
                Item item, ItemLabel label, BigDecimal quantity, PortfolioReturns.ItemReturn itemReturn) {
            return new ItemResponse(
                    item.key().text(), item.key().kind(), item.key().instrumentId(), label.symbol(), label.name(),
                    label.market(), label.currency(), ApiSupport.decimal(quantity), ApiSupport.decimal(item.valueKrw()),
                    ApiSupport.decimal(item.targetWeightPct()), ApiSupport.decimal(item.currentWeightPct()),
                    ApiSupport.decimal(item.driftPp()), ApiSupport.decimal(item.tolerancePp()), item.state(),
                    itemReturn == null ? null : ApiSupport.decimal(itemReturn.averageCost()),
                    itemReturn == null ? null : ApiSupport.decimal(itemReturn.price()),
                    itemReturn == null ? null : ApiSupport.decimal(itemReturn.returnPct()));
        }
    }

    /** 배정된 슬롯 하나(계좌별). */
    record HoldingResponse(
            UUID allocationId,
            UUID assetSlotId,
            UUID accountId,
            String key,
            String quantity,
            String price,
            Instant priceAsOf,
            String fxRate,
            String valueKrw,
            CalculationStatus calculationStatus,
            Freshness freshness,
            boolean excluded) {

        static HoldingResponse of(HoldingValue value) {
            TargetKey key = value.holding().kind() == SlotKind.SECURITY
                    ? TargetKey.security(value.holding().instrumentId())
                    : TargetKey.cash(value.holding().currency());
            return new HoldingResponse(
                    value.holding().allocationId(), value.holding().assetSlotId(), value.holding().accountId(),
                    key.text(), ApiSupport.decimal(value.holding().quantity()),
                    value.price() == null ? null : ApiSupport.decimal(value.price().value()),
                    value.price() == null ? null : value.price().asOf(),
                    value.fx() == null ? null : ApiSupport.decimal(value.fx().value()),
                    ApiSupport.decimal(value.valuation().valueKrw()), value.valuation().status(),
                    value.valuation().freshness(), value.excluded());
        }
    }

    /**
     * @param partialView 계좌 필터로 일부 구성 자산만 보여 주는 중이면 true. 비중은 필터와 무관하게 전체 기준이다.
     */
    record PortfolioDetailResponse(
            PortfolioResponse portfolio, List<ItemResponse> items, List<HoldingResponse> holdings,
            boolean partialView, int draftVersion, String realizedProfitKrw) {
    }

    record AllocationResponse(
            UUID allocationId,
            UUID portfolioId,
            UUID assetSlotId,
            UUID accountId,
            String accountName,
            String key,
            SlotKind kind,
            UUID instrumentId,
            String symbol,
            String name,
            String currency,
            String quantity,
            Instant validFrom,
            Instant validTo,
            int version) {

        static AllocationResponse of(AllocationView view) {
            AllocationRow allocation = view.allocation();
            ItemLabel label = view.label();
            return new AllocationResponse(
                    allocation.id(), allocation.portfolioId(), allocation.assetSlotId(), view.slot().accountId(),
                    view.accountName(), label.key().text(), label.key().kind(), label.key().instrumentId(),
                    label.symbol(), label.name(), label.currency(),
                    ApiSupport.decimal(allocation.quantity()), allocation.validFrom(), allocation.validTo(),
                    allocation.version());
        }
    }

    record TargetResponse(
            String key,
            SlotKind kind,
            UUID instrumentId,
            String symbol,
            String name,
            String currency,
            String label,
            String targetWeightPct,
            String tolerancePp) {

        static TargetResponse of(Target target, ItemLabel label) {
            return new TargetResponse(
                    target.key().text(), target.key().kind(), target.key().instrumentId(), label.symbol(),
                    label.name(), label.currency(), displayLabel(label),
                    ApiSupport.decimal(target.weightPct()), ApiSupport.decimal(target.tolerancePp()));
        }

        static List<TargetResponse> list(List<Target> targets, Map<TargetKey, ItemLabel> labels) {
            return targets.stream().map(target -> of(target, labels.get(target.key()))).toList();
        }
    }

    record DraftResponse(
            int version,
            Integer basePlanVersionNumber,
            List<TargetResponse> targets,
            String targetWeightSum,
            String defaultTolerancePp,
            String reportTitle,
            String reportSummary,
            String thesisMarkdown,
            String changeReason,
            boolean aiWritten,
            Instant updatedAt) {

        static DraftResponse of(DraftView view) {
            return new DraftResponse(
                    view.draft().version(), view.basePlanVersionNumber(),
                    TargetResponse.list(view.targets(), view.labels()), ApiSupport.decimal(view.targetWeightSum()),
                    ApiSupport.decimal(view.draft().defaultTolerancePp()), view.draft().reportTitle(),
                    view.draft().reportSummary(), view.draft().thesisMarkdown(), view.draft().changeReason(),
                    view.draft().aiWritten(), view.draft().updatedAt());
        }
    }

    record PublishedResponse(
            UUID planVersionId, int versionNumber, Instant effectiveFrom, UUID recalculationRequestId) {
    }

    /** 편집·복원용 원문. */
    record PlanDetailResponse(
            int versionNumber,
            Instant effectiveFrom,
            String changeReason,
            String defaultTolerancePp,
            String reportTitle,
            String reportSummary,
            String thesisMarkdown,
            List<TargetResponse> targets) {

        static PlanDetailResponse of(PlanDetail detail) {
            PlanVersionRow plan = detail.plan();
            return new PlanDetailResponse(
                    plan.versionNo(), plan.effectiveFrom(), plan.changeReason(),
                    ApiSupport.decimal(plan.defaultTolerancePp()), plan.reportTitle(), plan.reportSummary(),
                    detail.thesisMarkdown(), TargetResponse.list(detail.targets(), detail.labels()));
        }
    }

    record OutlineResponse(int level, String text, String anchor) {

        static List<OutlineResponse> list(List<OutlineEntry> outline) {
            return outline.stream()
                    .map(entry -> new OutlineResponse(entry.level(), entry.text(), entry.anchor()))
                    .toList();
        }
    }

    /** 리포트 뷰어용 읽기 모델. 시세·평가액·현재 비중·이탈은 없다. */
    record ReportResponse(
            UUID portfolioId,
            String portfolioName,
            int versionNumber,
            Instant effectiveFrom,
            String changeReason,
            String title,
            String summary,
            String thesisMarkdown,
            List<OutlineResponse> outline,
            List<TargetResponse> targets,
            int readingMinutes,
            Integer previousVersionNumber,
            Integer nextVersionNumber) {

        static ReportResponse of(ReportView view) {
            PlanVersionRow plan = view.plan();
            return new ReportResponse(
                    view.portfolio().id(), view.portfolio().name(), plan.versionNo(), plan.effectiveFrom(),
                    plan.changeReason(), plan.reportTitle(), plan.reportSummary(), view.thesisMarkdown(),
                    OutlineResponse.list(view.outline()), TargetResponse.list(view.targets(), view.labels()),
                    plan.readingMinutes(), view.previousVersionNumber(), view.nextVersionNumber());
        }
    }

    record ReviewResponse(
            UUID reviewId,
            UUID portfolioId,
            int planVersionNumber,
            Instant reviewedAt,
            String decision,
            String supportingEvidenceMarkdown,
            String opposingEvidenceMarkdown,
            Instant nextCheckAt,
            UUID correctionOfReviewId) {

        static ReviewResponse of(ReviewRow review) {
            return new ReviewResponse(
                    review.id(), review.portfolioId(), review.planVersionNo(), review.reviewedAt(), review.decision(),
                    review.supportingMarkdown(), review.opposingMarkdown(), review.nextCheckAt(),
                    review.correctionOfReviewId());
        }
    }

    /** 금액을 비운 스냅샷은 금액이 null이고 redactionReason이 있다. */
    record SnapshotResponse(
            UUID snapshotId,
            Instant valuationAt,
            Instant createdAt,
            Integer planVersionNumber,
            String totalValueKrw,
            String knownValueKrw,
            CalculationStatus calculationStatus,
            Freshness freshness,
            PriceSource priceSource,
            Instant priceAsOfMin,
            Instant priceAsOfMax,
            List<UUID> unknownAssetSlotIds,
            List<UUID> excludedAssetSlotIds,
            String redactionReason,
            Instant redactedAt) {

        static SnapshotResponse of(SnapshotRow row) {
            return new SnapshotResponse(
                    row.id(), row.valuationAt(), row.createdAt(), row.planVersionNo(),
                    ApiSupport.decimal(row.totalValueKrw()), ApiSupport.decimal(row.knownValueKrw()), row.status(),
                    row.freshness(), row.priceSource(), row.priceAsOfMin(), row.priceAsOfMax(),
                    row.unknownAssetSlotIds(), row.excludedAssetSlotIds(), row.redactionReason(), row.redactedAt());
        }
    }

    record SnapshotDetailResponse(SnapshotResponse snapshot, List<ItemResponse> items, Map<String, Integer> inputs) {

        static SnapshotDetailResponse of(SnapshotDetail detail) {
            return new SnapshotDetailResponse(
                    SnapshotResponse.of(detail.snapshot()),
                    detail.items().stream().map(item -> ItemResponse.of(item, detail.labels().get(item.key()), null, null)).toList(),
                    detail.inputCounts());
        }
    }

    /** 표에 쓸 이름: 종목이면 "이름 (심볼)", 현금이면 "현금 (통화)". 사용자 입력 글자가 아니다. */
    static String displayLabel(ItemLabel label) {
        if (label.key().kind() == SlotKind.CASH) {
            return "현금 (" + label.currency() + ")";
        }
        return label.name() == null ? "알 수 없는 종목" : label.name() + " (" + label.symbol() + ")";
    }
}
