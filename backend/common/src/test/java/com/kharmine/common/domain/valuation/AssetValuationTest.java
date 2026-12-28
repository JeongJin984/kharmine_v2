package com.kharmine.common.domain.valuation;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.Position;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import com.kharmine.common.domain.valuation.AssetValuation.Summary;
import com.kharmine.common.domain.valuation.AssetValuation.ValuedPosition;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 평가 규칙 단위 테스트 (SPEC 9장, TEST 3장 fixture: 기준 14:59Z, 평가 15:05Z). */
class AssetValuationTest {

    private static final Instant AS_OF = Instant.parse("2026-12-21T14:59:00Z");
    private static final Instant VALUATION_AT = Instant.parse("2026-12-21T15:05:00Z");

    private static Quote quote(String value) {
        return new Quote(new BigDecimal(value), AS_OF, PriceSource.MOCK, AS_OF, null);
    }

    private static Position security(String quantity, String currency, Quote price, Quote fx) {
        return new Position(UUID.randomUUID(), SlotKind.SECURITY, currency, new BigDecimal(quantity), price, fx);
    }

    private static Position cash(String amount, String currency, Quote fx) {
        return new Position(UUID.randomUUID(), SlotKind.CASH, currency, new BigDecimal(amount), null, fx);
    }

    private static List<ValuedPosition> valued(Position... positions) {
        return List.of(positions).stream().map(p -> AssetValuation.value(p, VALUATION_AT)).toList();
    }

    @Test
    void fixtureTotalsTenMillionWon() {
        // X 90×50,000 + Z 20×100,000 + Y 50×50,000 + 현금 1,000,000 = 10,000,000
        List<ValuedPosition> positions = valued(
                security("90", "KRW", quote("50000"), null),
                security("20", "KRW", quote("100000"), null),
                security("50", "KRW", quote("50000"), null),
                cash("1000000", "KRW", null));

        assertThat(positions).extracting(ValuedPosition::valueKrw)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(
                        new BigDecimal("4500000"), new BigDecimal("2000000"), new BigDecimal("2500000"),
                        new BigDecimal("1000000"));
        Summary summary = AssetValuation.summarize(positions);
        assertThat(summary.totalValueKrw()).isEqualByComparingTo("10000000");
        assertThat(summary.status()).isEqualTo(CalculationStatus.COMPLETE);
        assertThat(summary.freshness()).isEqualTo(Freshness.FRESH);
        assertThat(summary.priceSource()).isEqualTo(PriceSource.MOCK);
    }

    @Test
    void usdHoldingIsConvertedWithTheFixedDirectionRate() {
        // USD 10주 × 100 × 1,400 = 1,400,000 KRW
        ValuedPosition position =
                AssetValuation.value(security("10", "USD", quote("100"), quote("1400")), VALUATION_AT);

        assertThat(position.valueKrw()).isEqualByComparingTo("1400000");
        assertThat(position.status()).isEqualTo(CalculationStatus.COMPLETE);
    }

    @Test
    void missingPriceIsNotZeroAndMakesTheTotalUnknown() {
        Position known = security("90", "KRW", quote("50000"), null);
        Position missing = security("50", "KRW", null, null);
        List<ValuedPosition> positions =
                List.of(AssetValuation.value(known, VALUATION_AT), AssetValuation.value(missing, VALUATION_AT));

        assertThat(positions.get(1).valueKrw()).isNull();
        assertThat(positions.get(1).status()).isEqualTo(CalculationStatus.INCOMPLETE);
        assertThat(positions.get(1).freshness()).isEqualTo(Freshness.MISSING);
        Summary summary = AssetValuation.summarize(positions);
        assertThat(summary.totalValueKrw()).isNull();
        assertThat(summary.knownValueKrw()).isEqualByComparingTo("4500000");
        assertThat(summary.status()).isEqualTo(CalculationStatus.INCOMPLETE);
        assertThat(summary.unknownAssetSlotIds()).containsExactly(missing.assetSlotId());
    }

    @Test
    void missingFxRateAlsoMakesTheTotalUnknown() {
        Summary summary = AssetValuation.summarize(valued(
                security("10", "USD", quote("100"), null), cash("5", "USD", null), cash("1", "KRW", null)));

        assertThat(summary.totalValueKrw()).isNull();
        assertThat(summary.knownValueKrw()).isEqualByComparingTo("1");
        assertThat(summary.unknownAssetSlotIds()).hasSize(2);
    }

    @Test
    void allZeroIsZeroValueWithATotalOfZero() {
        Summary summary = AssetValuation.summarize(valued(
                security("0", "KRW", quote("50000"), null), cash("0", "KRW", null)));

        assertThat(summary.status()).isEqualTo(CalculationStatus.ZERO_VALUE);
        assertThat(summary.totalValueKrw()).isEqualByComparingTo("0");
        assertThat(AssetValuation.summarize(List.of()).status()).isEqualTo(CalculationStatus.ZERO_VALUE);
    }

    @Test
    void negativeCashIsUnsupportedAndExcluded() {
        List<ValuedPosition> positions = valued(cash("-2000", "KRW", null), security("1", "KRW", quote("500"), null));

        assertThat(positions.get(0).status()).isEqualTo(CalculationStatus.UNSUPPORTED);
        assertThat(positions.get(0).valueKrw()).isNull();
        Summary summary = AssetValuation.summarize(positions);
        assertThat(summary.status()).isEqualTo(CalculationStatus.UNSUPPORTED);
        assertThat(summary.totalValueKrw()).isNull();
        assertThat(summary.knownValueKrw()).isEqualByComparingTo("500");
    }

    @Test
    void aRateFromBeforeAHolidayStaysFreshWhileTheProviderKeepsConfirmingIt() {
        Instant threeDaysAgo = VALUATION_AT.minus(Duration.ofDays(3));
        Instant justNow = VALUATION_AT.minusSeconds(60);
        Quote confirmed = new Quote(new BigDecimal("1400"), threeDaysAgo, PriceSource.LIVE, justNow, null);
        Quote notConfirmed = new Quote(
                new BigDecimal("1400"), threeDaysAgo, PriceSource.LIVE, VALUATION_AT.minus(Duration.ofHours(37)), null);
        Quote failed = new Quote(
                new BigDecimal("1400"), threeDaysAgo, PriceSource.LIVE, justNow, VALUATION_AT.minusSeconds(1));
        Quote frozen = new Quote(
                new BigDecimal("1400"), VALUATION_AT.minus(Duration.ofDays(11)), PriceSource.LIVE, justNow, null);
        assertThat(AssetValuation.fxFreshness(confirmed, VALUATION_AT)).isEqualTo(Freshness.FRESH);
        for (Quote stale : List.of(notConfirmed, failed, frozen)) {
            assertThat(AssetValuation.fxFreshness(stale, VALUATION_AT)).isEqualTo(Freshness.STALE);
        }
        assertThat(AssetValuation.fxFreshness(null, VALUATION_AT)).isEqualTo(Freshness.MISSING);
        // 가격에는 적용하지 않는다.
        assertThat(AssetValuation.value(security("2", "KRW", confirmed, null), VALUATION_AT).freshness())
                .isEqualTo(Freshness.STALE);
    }

    @Test
    void stalePriceIsStillUsedButMarkedStale() {
        Quote old = new Quote(new BigDecimal("50000"), VALUATION_AT.minus(Duration.ofHours(37)), PriceSource.MOCK,
                VALUATION_AT.minus(Duration.ofHours(37)), null);
        Quote failedSince = new Quote(new BigDecimal("50000"), AS_OF, PriceSource.MOCK, AS_OF, AS_OF.plusSeconds(60));
        Quote recoveredSince = new Quote(
                new BigDecimal("50000"), AS_OF, PriceSource.MOCK, AS_OF, AS_OF.minusSeconds(60));
        Quote boundary = new Quote(new BigDecimal("50000"), VALUATION_AT.minus(Duration.ofHours(36)),
                PriceSource.MOCK, AS_OF, null);

        for (Quote stale : List.of(old, failedSince)) {
            ValuedPosition position = AssetValuation.value(security("2", "KRW", stale, null), VALUATION_AT);
            assertThat(position.freshness()).isEqualTo(Freshness.STALE);
            // 실패했다고 0원이 되지 않는다. 마지막 가격으로 계산한다.
            assertThat(position.valueKrw()).isEqualByComparingTo("100000");
        }
        assertThat(AssetValuation.value(security("2", "KRW", recoveredSince, null), VALUATION_AT).freshness())
                .isEqualTo(Freshness.FRESH);
        assertThat(AssetValuation.value(security("2", "KRW", boundary, null), VALUATION_AT).freshness())
                .isEqualTo(Freshness.FRESH);
    }

    @Test
    void priceFromAfterTheValuationTimeIsNotUsed() {
        Quote future = new Quote(new BigDecimal("1"), VALUATION_AT.plusSeconds(1), PriceSource.MOCK, null, null);

        assertThat(AssetValuation.value(security("2", "KRW", future, null), VALUATION_AT).status())
                .isEqualTo(CalculationStatus.INCOMPLETE);
    }

    @Test
    void mixedSourcesAreReportedAsMixed() {
        Quote live = new Quote(new BigDecimal("10"), AS_OF, PriceSource.LIVE, AS_OF, null);
        Summary summary = AssetValuation.summarize(valued(
                security("1", "KRW", quote("10"), null), security("1", "KRW", live, null)));

        assertThat(summary.priceSource()).isEqualTo(PriceSource.MIXED);
        // 현금만 있으면 시세 구분이 없다.
        assertThat(AssetValuation.summarize(valued(cash("1", "KRW", null))).priceSource()).isNull();
    }

    @Test
    void eachPositionIsRoundedToTheStorageScaleBeforeSumming() {
        ValuedPosition position = AssetValuation.value(
                security("0.3333333333", "USD", quote("3.3333333333"), quote("1400.123456789012")), VALUATION_AT);

        assertThat(position.valueKrw().scale()).isEqualTo(10);
        // 0.3333333333 × 3.3333333333 × 1400.123456789012 = 1555.692729… → HALF_EVEN으로 10자리
        assertThat(position.valueKrw()).isEqualTo(new BigDecimal("0.3333333333")
                .multiply(new BigDecimal("3.3333333333"))
                .multiply(new BigDecimal("1400.123456789012"))
                .setScale(10, java.math.RoundingMode.HALF_EVEN));
    }
}
