package com.kharmine.common.domain.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.portfolio.WeightedPurchase.Line;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WeightedPurchaseTest {

    private static final TargetKey ITEM = TargetKey.security(new UUID(0, 1));

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    @Test
    void roundsDownToWholeSharesAndKeepsTheRestAsCash() {
        // 1,000,000의 50% = 500,000 → 70,000원짜리 7주(490,000). 나머지는 현금.
        var result = WeightedPurchase.of(
                n("1000000"), List.of(Line.security(ITEM, n("50"), n("70000"), BigDecimal.ONE, false)));
        assertThat(result.quantities().getFirst()).isEqualByComparingTo("7");
        assertThat(result.remainingKrw()).isEqualByComparingTo("510000");
    }

    @Test
    void convertsForeignPricesAndNeverSpendsMoreThanTheTotal() {
        var result = WeightedPurchase.of(n("1000000"), List.of(
                Line.security(ITEM, n("60"), n("123.45"), n("1390.5"), true),
                Line.foreignCash(TargetKey.cash("USD"), n("40"), n("1390.5"))));
        assertThat(result.quantities().get(0).stripTrailingZeros().scale()).isLessThanOrEqualTo(6);
        assertThat(result.quantities().get(1)).isEqualByComparingTo("287.66");
        assertThat(result.remainingKrw()).isBetween(BigDecimal.ZERO, n("20"));
    }

    @Test
    void returnsZeroWhenNotEvenOneShareFits() {
        var result = WeightedPurchase.of(
                n("10000"), List.of(Line.security(ITEM, n("100"), n("70000"), BigDecimal.ONE, false)));
        assertThat(result.quantities().getFirst()).isEqualByComparingTo("0");
        assertThat(result.remainingKrw()).isEqualByComparingTo("10000");
    }
}
