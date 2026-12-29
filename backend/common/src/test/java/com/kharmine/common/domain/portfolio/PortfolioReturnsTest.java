package com.kharmine.common.domain.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.ledger.LedgerMath;
import com.kharmine.common.domain.portfolio.PortfolioReturns.Lot;
import com.kharmine.common.domain.portfolio.PortfolioReturns.Result;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PortfolioReturnsTest {

    private static final TargetKey A = TargetKey.security(new UUID(0, 1));
    private static final TargetKey B = TargetKey.security(new UUID(0, 2));

    @Test
    void itemsUseTheListingCurrencyAndTheTotalUsesOneRateForCostAndValue() {
        Result result = PortfolioReturns.evaluate(List.of(
                lot(A, "10", "100", "110", "1", false),
                lot(B, "10", "10", "8", "1400", false)));
        assertThat(result.items().get(A).returnPct()).isEqualByComparingTo("10");
        assertThat(result.items().get(B).returnPct()).isEqualByComparingTo("-20");
        // 매입 1,000 + 140,000, 평가 1,100 + 112,000
        assertThat(result.profitKrw()).isEqualByComparingTo("-27900");
        assertThat(result.returnPct()).isEqualByComparingTo("-19.787234");
        assertThat(result.excludedCount()).isZero();
    }

    @Test
    void theSameInstrumentInTwoAccountsIsOneWeightedItem() {
        Result result = PortfolioReturns.evaluate(List.of(
                lot(A, "10", "100", "150", "1", false), lot(A, "30", "200", "150", "1", false)));
        assertThat(result.items().get(A).averageCost()).isEqualByComparingTo("175");
        assertThat(result.items().get(A).returnPct()).isEqualByComparingTo("-14.285714");
    }

    @Test
    void unknownCostAndUnsupportedAreLeftOutAndCounted() {
        Result result = PortfolioReturns.evaluate(List.of(
                lot(A, "10", "100", "110", "1", false), lot(B, "10", null, "8", "1", false),
                lot(TargetKey.security(new UUID(0, 3)), "1", "5", null, "1", true)));
        assertThat(result.returnPct()).isEqualByComparingTo("10");
        assertThat(result.excludedCount()).isEqualTo(2);
        assertThat(result.items().get(B).returnPct()).isNull();
    }

    @Test
    void aGainOfMoreThanTenTimesIsStillShown() {
        Result result = PortfolioReturns.evaluate(List.of(lot(A, "3", "1000", "71000", "1", false)));
        assertThat(result.items().get(A).returnPct()).isEqualByComparingTo("7000");
        assertThat(result.returnPct()).isEqualByComparingTo("7000");
    }

    @Test
    void aMissingPriceOrRateLeavesNoTotal() {
        for (Lot missing : List.of(lot(B, "1", "10", null, "1", false), lot(B, "1", "10", "10", null, false))) {
            Result result = PortfolioReturns.evaluate(List.of(lot(A, "10", "100", "110", "1", false), missing));
            assertThat(result.returnPct()).isNull();
            assertThat(result.profitKrw()).isNull();
            assertThat(result.items().get(A).returnPct()).isEqualByComparingTo("10");
        }
    }

    @Test
    void nothingToCompareIsNotZeroPercent() {
        assertThat(PortfolioReturns.evaluate(List.of()).returnPct()).isNull();
        assertThat(PortfolioReturns.evaluate(List.of(lot(A, "0", "100", "110", "1", false))).items()).isEmpty();
        assertThat(PortfolioReturns.evaluate(List.of(lot(A, "1", "0", "110", "1", false))).returnPct()).isNull();
    }

    @Test
    void mixingWeighsByQuantityAndStartsOverFromZero() {
        assertThat(mix("10", "100", "30", "200")).isEqualByComparingTo("175");
        assertThat(mix("0", "100", "10", "200")).isEqualByComparingTo("200");
        assertThat(mix("10", "100", "0", null)).isEqualByComparingTo("100");
        assertThat(mix("10", null, "10", "200")).isNull();
    }

    private static BigDecimal mix(String quantityA, String costA, String quantityB, String costB) {
        return LedgerMath.mixCost(number(quantityA), number(costA), number(quantityB), number(costB));
    }

    private static Lot lot(TargetKey key, String quantity, String cost, String price, String fx, boolean excluded) {
        return new Lot(key, number(quantity), number(cost), number(price), number(fx), excluded);
    }

    private static BigDecimal number(String value) {
        return value == null ? null : new BigDecimal(value);
    }
}
