package com.kharmine.common.domain.portfolio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.PortfolioValuation.DriftState;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Holding;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Item;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Result;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.Position;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 포트폴리오 평가 단위·속성 테스트 (SPEC 8·9장, TEST 3장 fixture, TEST 6장 속성). */
class PortfolioValuationTest {

    private static final Instant AS_OF = Instant.parse("2026-12-21T14:59:00Z");
    private static final Instant VALUATION_AT = Instant.parse("2026-12-21T15:05:00Z");
    private static final UUID X = UUID.fromString("018f0000-0000-7000-8000-00000000000a");
    private static final UUID Y = UUID.fromString("018f0000-0000-7000-8000-00000000000b");
    private static final UUID Z = UUID.fromString("018f0000-0000-7000-8000-00000000000c");
    private static final BigDecimal TOLERANCE = new BigDecimal("3");

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static Quote quote(String price) {
        return new Quote(d(price), AS_OF, PriceSource.MOCK, AS_OF, null);
    }

    private static Holding security(UUID instrument, String quantity, Quote price) {
        UUID slot = UUID.randomUUID();
        return new Holding(
                slot, TargetKey.security(instrument),
                AssetValuation.value(new Position(slot, SlotKind.SECURITY, "KRW", d(quantity), price, null), VALUATION_AT),
                false);
    }

    private static Holding cash(String amount) {
        UUID slot = UUID.randomUUID();
        return new Holding(
                slot, TargetKey.cash("KRW"),
                AssetValuation.value(new Position(slot, SlotKind.CASH, "KRW", d(amount), null, null), VALUATION_AT),
                false);
    }

    private static Target target(TargetKey key, String weight) {
        return new Target(key, d(weight), null);
    }

    private static List<Target> fixtureTargets() {
        return List.of(
                target(TargetKey.security(X), "40"), target(TargetKey.security(Y), "30"),
                target(TargetKey.security(Z), "20"), target(TargetKey.cash("KRW"), "10"));
    }

    private static Item item(Result result, TargetKey key) {
        return result.items().stream().filter(i -> i.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void fixtureGivesFortyFiveTwentyFiveTwentyTenAndPlusMinusFive() {
        // AT-19: 목표 X40/Y30/Z20/현금10, 허용 3%p → 총액 10,000,000, 현재 45/25/20/10, 이탈 +5/−5/0/0
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "90", quote("50000")), security(Z, "20", quote("100000")),
                        security(Y, "50", quote("50000")), cash("1000000")),
                fixtureTargets(), TOLERANCE);

        assertThat(result.totalValueKrw()).isEqualByComparingTo("10000000");
        assertThat(result.status()).isEqualTo(CalculationStatus.COMPLETE);
        assertThat(result.priceSource()).isEqualTo(PriceSource.MOCK);
        Item x = item(result, TargetKey.security(X));
        assertThat(x.currentWeightPct()).isEqualTo(d("45.000000"));
        assertThat(x.driftPp()).isEqualTo(d("5.000000"));
        assertThat(x.state()).isEqualTo(DriftState.OUT_OF_BAND);
        Item y = item(result, TargetKey.security(Y));
        assertThat(y.currentWeightPct()).isEqualTo(d("25.000000"));
        assertThat(y.driftPp()).isEqualTo(d("-5.000000"));
        assertThat(y.state()).isEqualTo(DriftState.OUT_OF_BAND);
        Item z = item(result, TargetKey.security(Z));
        assertThat(z.driftPp()).isEqualByComparingTo("0");
        assertThat(z.state()).isEqualTo(DriftState.IN_BAND);
        Item cashItem = item(result, TargetKey.cash("KRW"));
        assertThat(cashItem.currentWeightPct()).isEqualTo(d("10.000000"));
        assertThat(cashItem.state()).isEqualTo(DriftState.IN_BAND);
    }

    @Test
    void sameInstrumentInSeveralAccountsIsOneItem() {
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "60", quote("50000")), security(X, "40", quote("50000"))),
                List.of(target(TargetKey.security(X), "100")), TOLERANCE);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).valueKrw()).isEqualByComparingTo("5000000");
        assertThat(result.items().get(0).currentWeightPct()).isEqualTo(d("100.000000"));
    }

    @Test
    void driftExactlyAtTheToleranceIsInBand() {
        // AT-20: 현재 43 / 목표 40 / 허용 3 → 경계값은 허용 범위 안.
        Result atBoundary = PortfolioValuation.evaluate(
                List.of(security(X, "43", quote("1")), security(Y, "57", quote("1"))),
                List.of(target(TargetKey.security(X), "40"), target(TargetKey.security(Y), "60")), TOLERANCE);
        assertThat(item(atBoundary, TargetKey.security(X)).driftPp()).isEqualTo(d("3.000000"));
        assertThat(item(atBoundary, TargetKey.security(X)).state()).isEqualTo(DriftState.IN_BAND);
        assertThat(item(atBoundary, TargetKey.security(Y)).state()).isEqualTo(DriftState.IN_BAND);

        Result justOver = PortfolioValuation.evaluate(
                List.of(security(X, "43000001", quote("1")), security(Y, "56999999", quote("1"))),
                List.of(target(TargetKey.security(X), "40"), target(TargetKey.security(Y), "60")), TOLERANCE);
        assertThat(item(justOver, TargetKey.security(X)).driftPp()).isEqualTo(d("3.000001"));
        assertThat(item(justOver, TargetKey.security(X)).state()).isEqualTo(DriftState.OUT_OF_BAND);
    }

    @Test
    void itemToleranceOverridesTheDefault() {
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "45", quote("1")), security(Y, "55", quote("1"))),
                List.of(new Target(TargetKey.security(X), d("40"), d("10")), target(TargetKey.security(Y), "60")),
                TOLERANCE);

        assertThat(item(result, TargetKey.security(X)).state()).isEqualTo(DriftState.IN_BAND);
        assertThat(item(result, TargetKey.security(X)).tolerancePp()).isEqualTo(d("10.000000"));
        assertThat(item(result, TargetKey.security(Y)).state()).isEqualTo(DriftState.OUT_OF_BAND);
    }

    @Test
    void targetOnlyAndHoldingOnlyItemsAreBothListed() {
        // AT-22: 목표만 있는 항목은 실제 0, 보유만 있는 항목은 목표 0.
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "100", quote("1"))),
                List.of(target(TargetKey.security(Y), "100")), TOLERANCE);

        Item held = item(result, TargetKey.security(X));
        assertThat(held.targetWeightPct()).isEqualByComparingTo("0");
        assertThat(held.currentWeightPct()).isEqualTo(d("100.000000"));
        assertThat(held.driftPp()).isEqualTo(d("100.000000"));
        Item targeted = item(result, TargetKey.security(Y));
        assertThat(targeted.valueKrw()).isEqualByComparingTo("0");
        assertThat(targeted.currentWeightPct()).isEqualByComparingTo("0");
        assertThat(targeted.driftPp()).isEqualTo(d("-100.000000"));
    }

    @Test
    void oneMissingPriceRemovesTheTotalAndEveryWeight() {
        // AT-26: 일부 누락 → total·비중 null. 나머지를 100%로 다시 맞추지 않는다.
        Holding missing = security(Y, "50", null);
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "90", quote("50000")), missing, cash("1000000")), fixtureTargets(), TOLERANCE);

        assertThat(result.totalValueKrw()).isNull();
        assertThat(result.knownValueKrw()).isEqualByComparingTo("5500000");
        assertThat(result.status()).isEqualTo(CalculationStatus.INCOMPLETE);
        assertThat(result.unknownAssetSlotIds()).containsExactly(missing.assetSlotId());
        assertThat(result.items()).allSatisfy(i -> {
            assertThat(i.currentWeightPct()).isNull();
            assertThat(i.driftPp()).isNull();
            assertThat(i.state()).isEqualTo(DriftState.NOT_CALCULABLE);
        });
        // 아는 항목의 금액은 그대로 보여 준다.
        assertThat(item(result, TargetKey.security(X)).valueKrw()).isEqualByComparingTo("4500000");
        assertThat(item(result, TargetKey.security(Y)).valueKrw()).isNull();
    }

    @Test
    void staleQuoteIsCalculatedButUnverified() {
        // AT-27: 시세 실패 시 마지막 가격으로 계산 + STALE, 이탈 상태는 UNVERIFIED.
        Quote failed = new Quote(d("50000"), AS_OF, PriceSource.MOCK, AS_OF, AS_OF.plusSeconds(30));
        Quote old = new Quote(d("100000"), VALUATION_AT.minus(Duration.ofHours(40)), PriceSource.MOCK, null, null);
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "90", failed), security(Z, "20", old), security(Y, "50", quote("50000")),
                        cash("1000000")),
                fixtureTargets(), TOLERANCE);

        assertThat(result.totalValueKrw()).isEqualByComparingTo("10000000");
        assertThat(result.freshness()).isEqualTo(Freshness.STALE);
        assertThat(item(result, TargetKey.security(X)).state()).isEqualTo(DriftState.UNVERIFIED);
        assertThat(item(result, TargetKey.security(X)).driftPp()).isEqualTo(d("5.000000"));
        assertThat(item(result, TargetKey.security(Z)).state()).isEqualTo(DriftState.UNVERIFIED);
        // 최신 시세인 항목은 판정된다.
        assertThat(item(result, TargetKey.security(Y)).state()).isEqualTo(DriftState.OUT_OF_BAND);
    }

    @Test
    void zeroTotalHasNoWeights() {
        // AT-28: 전부 0 → 총액 0, 비중·이탈 null.
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "0", quote("50000")), cash("0")), fixtureTargets(), TOLERANCE);

        assertThat(result.status()).isEqualTo(CalculationStatus.ZERO_VALUE);
        assertThat(result.totalValueKrw()).isEqualByComparingTo("0");
        assertThat(result.items()).allSatisfy(i -> assertThat(i.currentWeightPct()).isNull());
        // 보유가 하나도 없어도 같다.
        assertThat(PortfolioValuation.evaluate(List.of(), fixtureTargets(), TOLERANCE).status())
                .isEqualTo(CalculationStatus.ZERO_VALUE);
    }

    @Test
    void unsupportedInstrumentIsLeftOutOfTheDenominatorOnly() {
        // AT-79: 지원하지 않는 종목은 총액·분모에서 빠지고 NOT_CALCULABLE, 나머지는 계산된다(가격 누락과 다르다).
        Holding unsupported = new Holding(
                UUID.randomUUID(), TargetKey.security(Z),
                AssetValuation.value(new Position(UUID.randomUUID(), SlotKind.SECURITY, "KRW", d("20"), null, null),
                        VALUATION_AT),
                true);
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "90", quote("50000")), security(Y, "50", quote("50000")), cash("1000000"),
                        unsupported),
                fixtureTargets(), TOLERANCE);

        assertThat(result.status()).isEqualTo(CalculationStatus.COMPLETE);
        assertThat(result.totalValueKrw()).isEqualByComparingTo("8000000");
        assertThat(result.excludedAssetSlotIds()).containsExactly(unsupported.assetSlotId());
        assertThat(result.unknownAssetSlotIds()).isEmpty();
        Item z = item(result, TargetKey.security(Z));
        assertThat(z.state()).isEqualTo(DriftState.NOT_CALCULABLE);
        assertThat(z.valueKrw()).isNull();
        assertThat(z.currentWeightPct()).isNull();
        // 4,500,000 / 8,000,000 = 56.25%
        assertThat(item(result, TargetKey.security(X)).currentWeightPct()).isEqualTo(d("56.250000"));
    }

    @Test
    void withoutAPublishedPlanThereAreWeightsButNoTargetsOrDrift() {
        Result result = PortfolioValuation.evaluate(
                List.of(security(X, "90", quote("50000")), cash("500000")), null, null);

        assertThat(result.totalValueKrw()).isEqualByComparingTo("5000000");
        Item x = item(result, TargetKey.security(X));
        assertThat(x.currentWeightPct()).isEqualTo(d("90.000000"));
        assertThat(x.targetWeightPct()).isNull();
        assertThat(x.driftPp()).isNull();
        assertThat(x.state()).isEqualTo(DriftState.NOT_CALCULABLE);
    }

    @Test
    void currentWeightsSumToOneHundredWithinTheAllowedRoundingError() {
        // 속성: 실제 비중 합 ≈ 100 (허용 오차 = 항목 수 × 0.0000005%p).
        Random random = new Random(20261221);
        for (int round = 0; round < 300; round++) {
            int count = 1 + random.nextInt(12);
            List<Holding> holdings = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String quantity = (1 + random.nextInt(100_000)) + "." + random.nextInt(1000);
                String price = (1 + random.nextInt(900_000)) + "." + random.nextInt(100);
                holdings.add(security(UUID.randomUUID(), quantity, quote(price)));
            }
            Result result = PortfolioValuation.evaluate(holdings, null, null);
            BigDecimal sum = result.items().stream()
                    .map(Item::currentWeightPct)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal allowed = d("0.0000005").multiply(BigDecimal.valueOf(result.items().size()));
            assertThat(sum.subtract(d("100")).abs()).isLessThanOrEqualTo(allowed);
            // 총액은 항목 평가액의 합과 정확히 같다.
            BigDecimal values = result.items().stream().map(Item::valueKrw).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(values).isEqualByComparingTo(result.totalValueKrw());
        }
    }

    @Test
    void allocatedPlusUnallocatedEqualsAllAssets() {
        // 속성: 같은 입력에서 전체 자산 = 배정 자산 + 미배정 자산.
        Random random = new Random(42);
        for (int round = 0; round < 100; round++) {
            List<Holding> all = new ArrayList<>();
            List<Holding> allocated = new ArrayList<>();
            List<Holding> unallocated = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                Holding holding = security(UUID.randomUUID(), Integer.toString(1 + random.nextInt(500)),
                        quote(Integer.toString(1 + random.nextInt(100_000))));
                all.add(holding);
                (random.nextBoolean() ? allocated : unallocated).add(holding);
            }
            BigDecimal whole = PortfolioValuation.evaluate(all, null, null).totalValueKrw();
            BigDecimal first = PortfolioValuation.evaluate(allocated, null, null).totalValueKrw();
            BigDecimal second = PortfolioValuation.evaluate(unallocated, null, null).totalValueKrw();
            assertThat(first.add(second)).isEqualByComparingTo(whole);
        }
    }

    @Test
    void targetSumMustBeExactlyOneHundredToPublish() {
        // AT-18: 95%, 100.000001%는 발행할 수 없다. 합계에는 허용 오차가 없다.
        TargetKey cashKey = TargetKey.cash("KRW");
        assertThatCode(() -> PlanTargets.requirePublishable(fixtureTargets(), TOLERANCE)).doesNotThrowAnyException();
        assertThatCode(() -> PlanTargets.requirePublishable(
                        List.of(target(TargetKey.security(X), "33.333333"), target(TargetKey.security(Y), "33.333333"),
                                target(cashKey, "33.333334")),
                        TOLERANCE))
                .doesNotThrowAnyException();
        for (String cashWeight : List.of("5", "10.000001", "9.999999")) {
            assertThatThrownBy(() -> PlanTargets.requirePublishable(
                            List.of(target(TargetKey.security(X), "40"), target(TargetKey.security(Y), "30"),
                                    target(TargetKey.security(Z), "20"), target(cashKey, cashWeight)),
                            TOLERANCE))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.TARGET_WEIGHT_SUM_INVALID);
                        assertThat(e.details()).containsKey("sum");
                    });
        }
        // 초안은 합계가 달라도 된다. 값 자체가 잘못되면 초안도 안 된다.
        assertThatCode(() -> PlanTargets.validateDraft(List.of(target(cashKey, "95")), TOLERANCE))
                .doesNotThrowAnyException();
        for (String bad : List.of("-1", "100.000001", "1.1234567")) {
            assertThatThrownBy(() -> PlanTargets.validateDraft(List.of(target(cashKey, bad)), TOLERANCE))
                    .isInstanceOf(DomainException.class);
        }
        assertThatThrownBy(() -> PlanTargets.validateDraft(
                        List.of(target(cashKey, "50"), target(cashKey, "50")), TOLERANCE))
                .isInstanceOf(DomainException.class);
    }

    @Test
    void targetKeyRoundTripsThroughItsText() {
        assertThat(TargetKey.parse("SECURITY:" + X)).isEqualTo(TargetKey.security(X));
        assertThat(TargetKey.parse("CASH:USD")).isEqualTo(TargetKey.cash("USD"));
        assertThat(TargetKey.security(X).text()).isEqualTo("SECURITY:" + X);
        for (String bad : new String[] {"", "CASH:usd", "SECURITY:not-a-uuid", "OTHER:1", null}) {
            assertThatThrownBy(() -> TargetKey.parse(bad)).isInstanceOf(DomainException.class);
        }
    }
}
