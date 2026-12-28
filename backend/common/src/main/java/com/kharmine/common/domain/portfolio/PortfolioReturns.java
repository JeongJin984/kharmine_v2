package com.kharmine.common.domain.portfolio;

import com.kharmine.common.domain.numeric.DecimalPolicy;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * 포트폴리오에 담은 단가 대비 수익률 (SPEC 9장, ADR 0024). 순수 계산이다.
 *
 * <pre>
 * 종목 수익률(%) = Σ수량×(현재가 − 담은 단가) / Σ수량×담은 단가 × 100      (상장 통화 기준)
 * 전체 수익률(%) = Σ(평가액 − 매입액) / Σ매입액 × 100                     (둘 다 현재 환율로 원화 환산)
 * </pre>
 *
 * <p>현금, 환율 변동, 수수료·세금·배당, 이미 판 손익은 넣지 않는다. 담은 단가를 모르거나 지원하지 않는 종목은 빼고
 * 몇 개를 뺐는지 알린다. 가격·환율이 없는 종목이 있으면 전체 수익률은 없다(일부를 전체처럼 보이지 않는다).
 */
public final class PortfolioReturns {

    /**
     * 배정된 종목 하나.
     *
     * @param averageCost 담은 단가. 모르면 null
     * @param price 현재가. 없으면 null
     * @param fxRate 1 상장통화 = fxRate KRW. 원화면 1, 없으면 null
     * @param excluded 제공자가 지원하지 않는 종목
     */
    public record Lot(
            TargetKey key, BigDecimal quantity, BigDecimal averageCost, BigDecimal price, BigDecimal fxRate,
            boolean excluded) {
    }

    /** 같은 종목을 계좌 구분 없이 합친 값. 계산할 수 없으면 null이다. */
    public record ItemReturn(BigDecimal averageCost, BigDecimal returnPct) {
    }

    public record Result(
            BigDecimal profitKrw, BigDecimal returnPct, int excludedCount, Map<TargetKey, ItemReturn> items) {
    }

    private PortfolioReturns() {
    }

    /** 두 몫을 합친 평균 단가. 수량이 있는 쪽의 단가를 모르면 합친 단가도 모른다. */
    public static BigDecimal mixCost(
            BigDecimal quantityA, BigDecimal costA, BigDecimal quantityB, BigDecimal costB) {
        if (quantityB.signum() <= 0) {
            return costA;
        }
        if (quantityA.signum() <= 0) {
            return costB == null ? null : DecimalPolicy.toAmountScale(costB);
        }
        if (costA == null || costB == null) {
            return null;
        }
        return DecimalPolicy.toAmountScale(DecimalPolicy.divide(
                quantityA.multiply(costA).add(quantityB.multiply(costB)), quantityA.add(quantityB)));
    }

    public static Result evaluate(Collection<Lot> lots) {
        Map<TargetKey, BigDecimal> quantities = new HashMap<>();
        Map<TargetKey, BigDecimal> costs = new HashMap<>();
        Map<TargetKey, BigDecimal> prices = new HashMap<>();
        BigDecimal costKrw = BigDecimal.ZERO;
        BigDecimal valueKrw = BigDecimal.ZERO;
        int excluded = 0;
        boolean priceMissing = false;
        for (Lot lot : lots) {
            if (lot.quantity().signum() <= 0) {
                continue;
            }
            BigDecimal before = quantities.getOrDefault(lot.key(), BigDecimal.ZERO);
            costs.put(lot.key(), mixCost(before, costs.get(lot.key()), lot.quantity(), lot.averageCost()));
            quantities.put(lot.key(), before.add(lot.quantity()));
            prices.put(lot.key(), lot.excluded() ? null : lot.price());
            if (lot.excluded() || lot.averageCost() == null) {
                excluded++;
            } else if (lot.price() == null || lot.fxRate() == null) {
                priceMissing = true;
            } else {
                BigDecimal krwQuantity = lot.quantity().multiply(lot.fxRate());
                costKrw = costKrw.add(krwQuantity.multiply(lot.averageCost()));
                valueKrw = valueKrw.add(krwQuantity.multiply(lot.price()));
            }
        }
        Map<TargetKey, ItemReturn> items = new HashMap<>();
        costs.forEach((key, cost) -> items.put(key, new ItemReturn(cost, percent(cost, prices.get(key)))));
        boolean known = !priceMissing && costKrw.signum() > 0;
        return new Result(
                known ? DecimalPolicy.toAmountScale(valueKrw.subtract(costKrw)) : null,
                known ? percent(costKrw, valueKrw) : null,
                excluded, Map.copyOf(items));
    }

    /** 매입이 0이면 비율이 없다. */
    private static BigDecimal percent(BigDecimal cost, BigDecimal value) {
        return cost == null || value == null || cost.signum() <= 0
                ? null
                : DecimalPolicy.toWeightScale(
                        DecimalPolicy.divide(value.subtract(cost).multiply(PlanTargets.HUNDRED), cost));
    }
}
