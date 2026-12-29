package com.kharmine.common.domain.valuation;

import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 보유 자산 평가 (SPEC 9장). 순수 계산이다.
 *
 * <pre>
 * 종목 평가액(KRW) = 수량 × 가격(상장 통화) × KRW 환산율
 * 현금 평가액(KRW) = 현금 × KRW 환산율        (KRW → KRW = 1)
 * </pre>
 *
 * <ul>
 *   <li>가격·환율이 없으면 0원이 아니라 "값 없음"이다. 하나라도 없으면 총액도 없다(INV-06·07).</li>
 *   <li>시세가 오래됐거나 마지막 갱신이 실패했으면 마지막 가격으로 계산하고 STALE로 표시한다.</li>
 *   <li>음수 현금은 평가하지 않는다(UNSUPPORTED).</li>
 * </ul>
 */
public final class AssetValuation {

    /** P0 시세 최신성 기준: 가격 기준시각으로부터 36시간. */
    public static final Duration FRESH_WINDOW = Duration.ofHours(36);
    /** 환율이 휴장 때문에 그대로일 수 있는 최대 기간. 긴 연휴보다 길게 두되, 제공자 값이 멈춘 것은 드러나게 한다(ADR 0017). */
    public static final Duration FX_CLOSED_WINDOW = Duration.ofDays(10);
    public static final String BASE_CURRENCY = "KRW";

    public enum CalculationStatus {
        COMPLETE,
        /** 가격·환율 누락. */
        INCOMPLETE,
        /** 분모(총액)가 0. */
        ZERO_VALUE,
        /** 음수 현금. */
        UNSUPPORTED
    }

    public enum Freshness {
        FRESH,
        STALE,
        MISSING
    }

    public enum PriceSource {
        MOCK,
        LIVE,
        MIXED
    }

    /** 저장된 최신 가격 또는 환율과, 그 종목·통화의 마지막 성공·실패 시각. */
    public record Quote(
            BigDecimal value, Instant asOf, PriceSource source, Instant lastSuccessAt, Instant lastFailureAt) {
    }

    /** {@code price}는 종목 슬롯에만, {@code fx}는 KRW가 아닌 통화에만 필요하다. 없으면 null. */
    public record Position(
            UUID assetSlotId, SlotKind kind, String currency, BigDecimal quantity, Quote price, Quote fx) {
    }

    public record ValuedPosition(
            UUID assetSlotId,
            BigDecimal valueKrw,
            CalculationStatus status,
            Freshness freshness,
            PriceSource priceSource) {
    }

    public record Summary(
            BigDecimal totalValueKrw,
            BigDecimal knownValueKrw,
            CalculationStatus status,
            Freshness freshness,
            PriceSource priceSource,
            List<UUID> unknownAssetSlotIds) {
    }

    private AssetValuation() {
    }

    public static ValuedPosition value(Position position, Instant valuationAt) {
        boolean needsFx = !BASE_CURRENCY.equals(position.currency());
        boolean security = position.kind() == SlotKind.SECURITY;
        // 평가 시각보다 뒤의 값은 쓰지 않는다(입력 asOf ≤ valuationAt).
        Quote price = usable(position.price(), valuationAt);
        Quote fx = usable(position.fx(), valuationAt);

        Freshness freshness = worst(
                security ? freshness(price, valuationAt) : Freshness.FRESH,
                needsFx ? fxFreshness(fx, valuationAt) : Freshness.FRESH);
        PriceSource source = mix(security && price != null ? price.source() : null,
                needsFx && fx != null ? fx.source() : null);

        if (!security && position.quantity().signum() < 0) {
            return new ValuedPosition(position.assetSlotId(), null, CalculationStatus.UNSUPPORTED, freshness, source);
        }
        if ((security && price == null) || (needsFx && fx == null)) {
            return new ValuedPosition(position.assetSlotId(), null, CalculationStatus.INCOMPLETE, freshness, source);
        }
        BigDecimal value = position.quantity();
        if (security) {
            value = value.multiply(price.value());
        }
        if (needsFx) {
            value = value.multiply(fx.value());
        }
        // 항목별 평가액을 저장 scale로 맞춘 뒤 그 합으로 총액을 낸다 (SPEC 4장).
        return new ValuedPosition(
                position.assetSlotId(), DecimalPolicy.toAmountScale(value), CalculationStatus.COMPLETE, freshness,
                source);
    }

    public static Summary summarize(Collection<ValuedPosition> positions) {
        BigDecimal known = BigDecimal.ZERO;
        List<UUID> unknown = new ArrayList<>();
        boolean unsupported = false;
        Freshness freshness = Freshness.FRESH;
        PriceSource source = null;
        for (ValuedPosition position : positions) {
            freshness = worst(freshness, position.freshness());
            source = mix(source, position.priceSource());
            switch (position.status()) {
                case COMPLETE, ZERO_VALUE -> known = known.add(position.valueKrw());
                case INCOMPLETE -> unknown.add(position.assetSlotId());
                case UNSUPPORTED -> unsupported = true;
            }
        }
        known = DecimalPolicy.toAmountScale(known);
        if (!unknown.isEmpty()) {
            // 일부만 아는 금액을 총액처럼 보여 주지 않는다.
            return new Summary(null, known, CalculationStatus.INCOMPLETE, freshness, source, List.copyOf(unknown));
        }
        if (unsupported) {
            return new Summary(null, known, CalculationStatus.UNSUPPORTED, freshness, source, List.of());
        }
        CalculationStatus status = known.signum() == 0 ? CalculationStatus.ZERO_VALUE : CalculationStatus.COMPLETE;
        return new Summary(known, known, status, freshness, source, List.of());
    }

    /**
     * 휴장일에는 새 환율이 나오지 않는다. 그래서 고시 시각이 아니라 제공자에게 마지막으로 확인한 시각으로 최신인지 본다
     * (jay 2026-12-28). 화면은 고시일을 따로 알려 준다.
     */
    public static Freshness fxFreshness(Quote fx, Instant valuationAt) {
        boolean confirmedOnClosedDays = fx != null
                && fx.lastSuccessAt() != null
                && !fx.asOf().plus(FX_CLOSED_WINDOW).isBefore(valuationAt);
        return freshness(
                confirmedOnClosedDays && fx.lastSuccessAt().isAfter(fx.asOf())
                        ? new Quote(fx.value(), fx.lastSuccessAt(), fx.source(), fx.lastSuccessAt(), fx.lastFailureAt())
                        : fx,
                valuationAt);
    }

    public static Freshness freshness(Quote quote, Instant valuationAt) {
        if (quote == null) {
            return Freshness.MISSING;
        }
        boolean recent = !quote.asOf().plus(FRESH_WINDOW).isBefore(valuationAt);
        boolean failedSinceLastSuccess = quote.lastFailureAt() != null
                && (quote.lastSuccessAt() == null || quote.lastFailureAt().isAfter(quote.lastSuccessAt()));
        return recent && !failedSinceLastSuccess ? Freshness.FRESH : Freshness.STALE;
    }

    private static Quote usable(Quote quote, Instant valuationAt) {
        return quote == null || quote.asOf().isAfter(valuationAt) ? null : quote;
    }

    private static Freshness worst(Freshness a, Freshness b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }

    private static PriceSource mix(PriceSource a, PriceSource b) {
        if (a == null) {
            return b;
        }
        if (b == null || a == b) {
            return a;
        }
        return PriceSource.MIXED;
    }
}
