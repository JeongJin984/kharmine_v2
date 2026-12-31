package com.kharmine.core.api.portfolio;

import com.kharmine.common.application.portfolio.PortfolioReturnsService;
import com.kharmine.common.application.portfolio.PortfolioReturnsService.Event;
import com.kharmine.common.application.portfolio.PortfolioReturnsService.Market;
import com.kharmine.common.application.portfolio.PortfolioReturnsService.OwnedPointView;
import com.kharmine.common.application.portfolio.PortfolioReturnsService.PointView;
import com.kharmine.common.application.portfolio.PortfolioReturnsService.Range;
import com.kharmine.common.application.portfolio.PortfolioReturnsService.Returns;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.portfolio.ReturnSeries.Interval;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 수익률 그래프 (REST_API 2.3, SPEC 9장, ADR 0041). 계산은 서비스가 하고 여기서는 모양만 바꾼다. */
@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasAuthority('portfolio:read:own')")
class PortfolioReturnsController {

    /** 매수·매도는 symbol·name·quantity, 입금·출금은 currency·amount만 있다. */
    record EventResponse(
            EntryType type, LocalDate tradeDate, String symbol, String name, String quantity, String currency,
            String amount) {

        static EventResponse of(Event event) {
            return new EventResponse(
                    event.type(), event.tradeDate(), event.symbol(), event.name(),
                    ApiSupport.decimal(event.quantity()), event.currency(), ApiSupport.decimal(event.amount()));
        }
    }

    /**
     * {@code date}는 그 기간의 마지막 거래일, {@code periodStart}는 그 기간의 첫 날. 수익률은 % 단위다.
     * {@code openPct}·{@code highPct}·{@code lowPct}는 캔들용이고 {@code cumulativeReturnPct}(종가)와 같은 기준의 누적 값이다.
     */
    record PointResponse(
            LocalDate date, LocalDate periodStart, String returnPct, String cumulativeReturnPct, String openPct,
            String highPct, String lowPct, List<EventResponse> events, int moreEventCount) {

        static PointResponse of(PointView view) {
            return new PointResponse(
                    view.point().date(), view.point().periodStart(), ApiSupport.decimal(view.point().returnPct()),
                    ApiSupport.decimal(view.point().cumulativeReturnPct()),
                    ApiSupport.decimal(view.point().openPct()), ApiSupport.decimal(view.point().highPct()),
                    ApiSupport.decimal(view.point().lowPct()),
                    view.events().stream().map(EventResponse::of).toList(), view.moreEventCount());
        }
    }

    /**
     * 매입가 기준 점. {@code returnPct}는 매입가 대비 %, {@code returnChangePp}는 그 기간의 변화(%p).
     * {@code profit} = {@code unrealizedProfit}(평가 손익) + {@code realizedProfit}(누적 확정 손익), {@code profitChange}는 그 기간의 변화.
     */
    record OwnedPointResponse(
            LocalDate date, LocalDate periodStart, String returnPct, String returnChangePp, String profit,
            String profitChange, String unrealizedProfit, String realizedProfit, List<EventResponse> events,
            int moreEventCount) {

        static OwnedPointResponse of(OwnedPointView view) {
            return new OwnedPointResponse(
                    view.point().date(), view.point().periodStart(), ApiSupport.decimal(view.point().returnPct()),
                    ApiSupport.decimal(view.point().returnChangePp()), ApiSupport.decimal(view.point().profit()),
                    ApiSupport.decimal(view.point().profitChange()), ApiSupport.decimal(view.point().unrealized()),
                    ApiSupport.decimal(view.point().realized()),
                    view.events().stream().map(EventResponse::of).toList(), view.moreEventCount());
        }
    }

    /** {@code points}는 기준가(가격 흐름), {@code ownPoints}는 매입가 기준 수익률·수익금이다. */
    record ReturnsResponse(
            Interval interval, Range range, Market market, LocalDate from, LocalDate to, List<PointResponse> points,
            List<OwnedPointResponse> ownPoints, String profitCurrency, int excludedInstrumentCount, PriceSource priceSource) {

        static ReturnsResponse of(Returns returns) {
            return new ReturnsResponse(
                    returns.interval(), returns.range(), returns.market(), returns.from(), returns.to(),
                    returns.points().stream().map(PointResponse::of).toList(),
                    returns.ownPoints().stream().map(OwnedPointResponse::of).toList(), returns.market().profitCurrency(),
                    returns.excludedInstrumentCount(),
                    returns.priceSource());
        }
    }

    private final PortfolioReturnsService returns;

    PortfolioReturnsController(PortfolioReturnsService returns) {
        this.returns = returns;
    }

    @GetMapping("/portfolios/{portfolioId}/returns")
    ApiResponse<ReturnsResponse> returns(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String range,
            @RequestParam(required = false) String market,
            HttpServletRequest request) {
        Interval chosenInterval = ApiSupport.enumValue(Interval.class, interval, "interval");
        Range chosenRange = ApiSupport.enumValue(Range.class, range, "range");
        Market chosenMarket = ApiSupport.enumValue(Market.class, market, "market");
        return ApiResponses.of(
                ReturnsResponse.of(returns.returns(
                        user.userId(), portfolioId, chosenInterval == null ? Interval.DAY : chosenInterval,
                        chosenRange == null ? Range.THREE_MONTHS : chosenRange,
                        chosenMarket == null ? Market.ALL : chosenMarket)),
                request);
    }
}
