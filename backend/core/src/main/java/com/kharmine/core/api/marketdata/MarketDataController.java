package com.kharmine.core.api.marketdata;

import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.RequestView;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.ledger.LedgerStore.HoldingRow;
import com.kharmine.common.application.marketdata.AssetQueryService;
import com.kharmine.common.application.marketdata.AssetQueryService.AllocationStatus;
import com.kharmine.common.application.marketdata.AssetQueryService.AssetRow;
import com.kharmine.common.application.marketdata.AssetQueryService.Assets;
import com.kharmine.common.application.marketdata.AssetQueryService.Filter;
import com.kharmine.common.application.marketdata.AssetQueryService.InstrumentGroup;
import com.kharmine.common.application.marketdata.MarketDataRequestService;
import com.kharmine.common.application.marketdata.MarketDataRequestService.Accepted;
import com.kharmine.common.application.marketdata.MarketDataRequestService.InstrumentQuote;
import com.kharmine.common.application.marketdata.MarketDataRequestService.Scope;
import com.kharmine.common.application.marketdata.MarketDataStore.MarketStatus;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.portfolio.PortfolioReturns.ItemReturn;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import com.kharmine.common.domain.valuation.AssetValuation.Summary;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 자산 조회와 시세 갱신 요청 (REST_API 2.2). 조회는 저장된 값만 읽고, 갱신은 작업을 접수만 한다(202).
 * 이 프로세스에는 시세 제공자 어댑터가 없다(D-14). 응답에 제공자 이름·키를 넣지 않는다.
 */
@RestController
@RequestMapping("/api/v1")
class MarketDataController {

    record RefreshRequest(String scope, String targetId, String trigger) {
    }

    /** 갱신 진행 상태. status: QUEUED / RUNNING / DONE / PARTIAL / FAILED. */
    record RefreshResponse(
            UUID refreshId, String status, int targetCount, int updatedCount, int failedCount, int skippedCount,
            UUID recalculationJobId) {

        static RefreshResponse of(RequestView request) {
            return new RefreshResponse(
                    request.id(), refreshStatus(request.status()), request.targetCount(), request.successCount(),
                    request.failedCount(), request.skippedCount(), null);
        }
    }

    record JobResponse(UUID jobRequestId, JobType jobType, JobStatus status, Instant createdAt, Instant updatedAt) {
    }

    /** 저장된 마지막 가격. 받은 적이 없으면 price·priceAsOf·priceSource가 null이고 freshness는 MISSING. */
    record QuoteResponse(
            UUID instrumentId, String currency, String price, Instant priceAsOf, Freshness freshness,
            PriceSource priceSource) {
    }

    /** priceSource는 시세 구분(MOCK이면 화면에 데모 표시). freshness는 전체 요약. pastFxRateDate는 오늘 고시가 아닌 환율을 쓸 때만. */
    record StatusResponse(
            MarketDataMode priceSource, Instant lastUpdatedAt, Instant lastFailureAt, Freshness freshness,
            LocalDate pastFxRateDate, int refreshButtonCooldownSeconds) {
    }

    record SummaryResponse(
            String totalValueKrw, String knownValueKrw, CalculationStatus calculationStatus, Freshness freshness,
            PriceSource priceSource, List<UUID> unknownAssetSlotIds) {

        static SummaryResponse of(Summary summary) {
            return new SummaryResponse(
                    ApiSupport.decimal(summary.totalValueKrw()), ApiSupport.decimal(summary.knownValueKrw()),
                    summary.status(), summary.freshness(), summary.priceSource(), summary.unknownAssetSlotIds());
        }
    }

    /** quantity가 null이면 전량 배정. */
    record AssetAllocation(UUID allocationId, UUID portfolioId, String portfolioName, String quantity) {
    }

    /** averageCost는 이 계좌에 남아 있는 수량의 이동평균 단가(상장 통화), returnPct는 그 단가 대비 수익률(%). 모르면 null. */
    record AssetItem(
            UUID assetSlotId,
            UUID accountId,
            String accountName,
            AssetAccountKind accountKind,
            String institutionLabel,
            SlotKind kind,
            UUID instrumentId,
            String symbol,
            String instrumentName,
            String market,
            String currency,
            String quantity,
            String averageCost,
            String returnPct,
            String price,
            Instant priceAsOf,
            String fxRate,
            String valueKrw,
            CalculationStatus calculationStatus,
            Freshness freshness,
            PriceSource priceSource,
            LocalDate lastEntryDate,
            AllocationStatus allocationStatus,
            String unallocatedQuantity,
            List<AssetAllocation> allocations) {

        static AssetItem of(AssetRow row) {
            HoldingRow holding = row.holding();
            return new AssetItem(
                    holding.assetSlotId(), holding.accountId(), row.account().name(), row.account().kind(),
                    row.account().institutionLabel(), holding.kind(), holding.instrumentId(), holding.symbol(),
                    holding.instrumentName(), holding.venueMic(), holding.currency(),
                    ApiSupport.decimal(holding.quantity()), ApiSupport.decimal(holding.averageCost()),
                    ApiSupport.decimal(AssetQueryService.returnOf(List.of(row)).returnPct()),
                    row.price() == null ? null : ApiSupport.decimal(row.price().value()),
                    row.price() == null ? null : row.price().asOf(),
                    row.fx() == null ? null : ApiSupport.decimal(row.fx().value()),
                    ApiSupport.decimal(row.valuation().valueKrw()), row.valuation().status(),
                    row.valuation().freshness(), row.valuation().priceSource(), holding.lastEntryDate(),
                    row.allocationStatus(), ApiSupport.decimal(row.unallocatedQuantity()),
                    row.allocations().stream()
                            .map(allocation -> new AssetAllocation(
                                    allocation.allocationId(), allocation.portfolioId(), allocation.portfolioName(),
                                    ApiSupport.decimal(allocation.quantity())))
                            .toList());
        }
    }

    record InstrumentItem(
            SlotKind kind, UUID instrumentId, String symbol, String instrumentName, String market, String currency,
            String quantity, String averageCost, String returnPct, SummaryResponse valuation,
            List<AssetItem> accounts) {

        static InstrumentItem of(InstrumentGroup group) {
            HoldingRow first = group.accounts().get(0).holding();
            ItemReturn itemReturn = AssetQueryService.returnOf(group.accounts());
            return new InstrumentItem(
                    group.kind(), group.instrumentId(), first.symbol(), first.instrumentName(), first.venueMic(),
                    group.currency(), ApiSupport.decimal(group.quantity()),
                    ApiSupport.decimal(itemReturn.averageCost()), ApiSupport.decimal(itemReturn.returnPct()),
                    SummaryResponse.of(group.valuation()),
                    group.accounts().stream().map(AssetItem::of).toList());
        }
    }

    /** view=ACCOUNT면 items, view=INSTRUMENT면 instruments가 채워진다. */
    record AssetsResponse(
            String view,
            Instant valuedAt,
            List<AssetItem> items,
            List<InstrumentItem> instruments,
            SummaryResponse filteredSubtotal,
            SummaryResponse unfilteredSummary) {
    }

    private final MarketDataRequestService marketData;
    private final AssetQueryService assets;

    MarketDataController(MarketDataRequestService marketData, AssetQueryService assets) {
        this.marketData = marketData;
        this.assets = assets;
    }

    @GetMapping("/assets")
    ApiResponse<AssetsResponse> assets(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false, defaultValue = "ACCOUNT") String view,
            @RequestParam(required = false) String accountId,
            @RequestParam(required = false) String institutionLabel,
            @RequestParam(required = false) String market,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false) String allocationStatus,
            HttpServletRequest request) {
        if (!view.equals("ACCOUNT") && !view.equals("INSTRUMENT")) {
            throw ApiSupport.invalid("view", "view는 ACCOUNT 또는 INSTRUMENT여야 합니다.");
        }
        Assets result = assets.assets(
                user.userId(),
                new Filter(
                        ApiSupport.uuid(accountId, "accountId"), blankToNull(institutionLabel), blankToNull(market),
                        blankToNull(currency), ApiSupport.uuid(instrumentId, "instrumentId"),
                        ApiSupport.enumValue(AllocationStatus.class, allocationStatus, "allocationStatus")));
        boolean byInstrument = view.equals("INSTRUMENT");
        return ApiResponses.of(
                new AssetsResponse(
                        view,
                        result.valuedAt(),
                        byInstrument ? List.of() : result.rows().stream().map(AssetItem::of).toList(),
                        byInstrument
                                ? AssetQueryService.groupByInstrument(result.rows()).stream()
                                        .map(InstrumentItem::of)
                                        .toList()
                                : List.of(),
                        SummaryResponse.of(result.filteredSubtotal()),
                        SummaryResponse.of(result.unfilteredSummary())),
                request);
    }

    @GetMapping("/instruments/{instrumentId}/quote")
    ApiResponse<QuoteResponse> quote(@PathVariable UUID instrumentId, HttpServletRequest request) {
        InstrumentQuote found = marketData.quote(instrumentId);
        Quote quote = found.quote();
        return ApiResponses.of(
                new QuoteResponse(
                        found.instrument().id(), found.instrument().currency(),
                        quote == null ? null : ApiSupport.decimal(quote.value()),
                        quote == null ? null : quote.asOf(), found.freshness(),
                        quote == null ? null : quote.source()),
                request);
    }

    @GetMapping("/market-data/status")
    ApiResponse<StatusResponse> status(@AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        MarketStatus status = marketData.status();
        Freshness freshness = status.trackedInstruments() == 0
                ? Freshness.MISSING
                : status.staleInstruments() > 0 ? Freshness.STALE : Freshness.FRESH;
        return ApiResponses.of(
                new StatusResponse(
                        status.mode(), status.lastSuccessAt(), status.lastFailureAt(), freshness,
                        marketData.pastFxRateDate(user.userId()).orElse(null), marketData.refreshButtonCooldownSeconds()),
                request);
    }

    /** 접수만 하고 202를 돌려준다. 진행 상태는 Location의 자원으로 조회한다. */
    @PostMapping("/market-data/refreshes")
    ResponseEntity<ApiResponse<RefreshResponse>> refresh(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody RefreshRequest body,
            HttpServletRequest request) {
        Accepted accepted = marketData.requestRefresh(
                user.userId(),
                ApiSupport.enumValue(Scope.class, body.scope(), "scope"),
                ApiSupport.uuid(body.targetId(), "targetId"),
                ApiSupport.enumValue(TriggerSource.class, body.trigger(), "trigger"));
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/market-data/refreshes/" + accepted.request().id()))
                .body(ApiResponses.of(RefreshResponse.of(accepted.request()), request));
    }

    @GetMapping("/market-data/refreshes/{refreshId}")
    ApiResponse<RefreshResponse> refreshStatus(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID refreshId, HttpServletRequest request) {
        return ApiResponses.of(RefreshResponse.of(marketData.refreshStatus(user.userId(), refreshId)), request);
    }

    @GetMapping("/me/jobs/{jobRequestId}")
    ApiResponse<JobResponse> job(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID jobRequestId,
            HttpServletRequest request) {
        RequestView view = marketData.ownJob(user.userId(), jobRequestId);
        return ApiResponses.of(
                new JobResponse(view.id(), view.type(), view.status(), view.createdAt(), view.updatedAt()), request);
    }

    /** QUEUED→QUEUED, RUNNING·STOP_REQUESTED→RUNNING, SUCCEEDED→DONE, PARTIAL_FAILED→PARTIAL, 그 밖→FAILED. */
    static String refreshStatus(JobStatus status) {
        return switch (status) {
            case QUEUED -> "QUEUED";
            case RUNNING, STOP_REQUESTED -> "RUNNING";
            case SUCCEEDED -> "DONE";
            case PARTIAL_FAILED -> "PARTIAL";
            default -> "FAILED";
        };
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
