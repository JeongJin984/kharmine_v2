package com.kharmine.common.domain.portfolio;

import com.kharmine.common.domain.numeric.DecimalPolicy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 총액과 비중을 살 수 있는 수량으로 바꾼다 (SPEC 11.1). 비중은 사용자가 정한 값이고 여기서 고르거나 바꾸지 않는다.
 * 수량은 총액을 넘지 않게 내림하고, 남는 돈은 원화 현금이 된다.
 */
public final class WeightedPurchase {

    private static final int FRACTIONAL_SCALE = 6;
    private static final int CASH_SCALE = 2;

    /**
     * @param price 종목의 현재가(상장 통화). 현금이면 1
     * @param fxRate 원화 환산 환율. 원화면 1
     * @param scale 수량의 소수 자릿수
     */
    public record Line(TargetKey key, BigDecimal weightPct, BigDecimal price, BigDecimal fxRate, int scale) {

        public static Line security(
                TargetKey key, BigDecimal weightPct, BigDecimal price, BigDecimal fxRate, boolean fractional) {
            return new Line(key, weightPct, price, fxRate, fractional ? FRACTIONAL_SCALE : 0);
        }

        public static Line foreignCash(TargetKey key, BigDecimal weightPct, BigDecimal fxRate) {
            return new Line(key, weightPct, BigDecimal.ONE, fxRate, CASH_SCALE);
        }
    }

    /** {@code quantities}는 입력과 같은 순서다. 1주도 살 수 없으면 0이다. */
    public record Result(List<BigDecimal> quantities, BigDecimal remainingKrw) {
    }

    private WeightedPurchase() {
    }

    public static Result of(BigDecimal totalKrw, List<Line> lines) {
        List<BigDecimal> quantities = new ArrayList<>();
        BigDecimal remaining = totalKrw;
        for (Line line : lines) {
            BigDecimal unitKrw = line.price().multiply(line.fxRate());
            BigDecimal budget = totalKrw.multiply(line.weightPct()).movePointLeft(2);
            BigDecimal quantity = unitKrw.signum() <= 0
                    ? BigDecimal.ZERO
                    : budget.divide(unitKrw, line.scale(), RoundingMode.DOWN);
            quantities.add(DecimalPolicy.toAmountScale(quantity));
            remaining = remaining.subtract(quantity.multiply(unitKrw));
        }
        // 1원 미만은 버린다.
        return new Result(List.copyOf(quantities), remaining.setScale(0, RoundingMode.DOWN));
    }
}
