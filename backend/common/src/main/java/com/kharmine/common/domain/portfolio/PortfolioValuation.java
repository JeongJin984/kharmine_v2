package com.kharmine.common.domain.portfolio;

import com.kharmine.common.domain.numeric.DecimalPolicy;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Summary;
import com.kharmine.common.domain.valuation.AssetValuation.ValuedPosition;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 포트폴리오 평가 (SPEC 8·9장). 순수 계산이다.
 *
 * <pre>
 * 총액         = 배정된 종목·현금 평가액의 합 (미배정 자산 제외)
 * 현재 비중(%) = 항목 평가액 / 총액 × 100
 * 이탈폭(%p)   = 현재 비중 − 목표 비중
 * 허용 초과    = abs(이탈폭) &gt; 허용 이탈폭   (경계값은 허용 범위 안)
 * </pre>
 *
 * <ul>
 *   <li>가격·환율이 하나라도 없으면 총액도, 모든 비중·이탈도 없다. 나머지를 100%로 다시 맞추지 않는다(INV-07).</li>
 *   <li>제공자가 지원하지 않는 종목은 그 슬롯만 총액·분모에서 빼고 나머지로 계산한다(가격 누락과 다르다).</li>
 *   <li>시세가 오래됐으면 마지막 가격으로 계산하되 UNVERIFIED로 표시한다.</li>
 *   <li>목표에 없는 보유는 목표 0, 목표만 있는 항목은 실제 0. 계획이 없으면 목표·이탈은 없다.</li>
 * </ul>
 */
public final class PortfolioValuation {

    public enum DriftState {
        IN_BAND,
        OUT_OF_BAND,
        /** 시세가 오래돼 확정할 수 없음. */
        UNVERIFIED,
        NOT_CALCULABLE
    }

    /** 배정된 슬롯 하나. {@code excluded}면 지원하지 않는 종목이라 계산에서 뺀다. */
    public record Holding(UUID assetSlotId, TargetKey key, ValuedPosition valued, boolean excluded) {
    }

    public record Item(
            TargetKey key,
            BigDecimal valueKrw,
            BigDecimal targetWeightPct,
            BigDecimal currentWeightPct,
            BigDecimal driftPp,
            BigDecimal tolerancePp,
            DriftState state) {
    }

    public record Result(
            BigDecimal totalValueKrw,
            BigDecimal knownValueKrw,
            CalculationStatus status,
            Freshness freshness,
            PriceSource priceSource,
            List<UUID> unknownAssetSlotIds,
            List<UUID> excludedAssetSlotIds,
            List<Item> items) {
    }

    private PortfolioValuation() {
    }

    /**
     * @param targets 현재 계획의 목표. 발행된 계획이 없으면 null
     * @param defaultTolerancePp 계획의 기본 허용 이탈폭. 계획이 없으면 null
     */
    public static Result evaluate(List<Holding> holdings, List<Target> targets, BigDecimal defaultTolerancePp) {
        List<ValuedPosition> included = new ArrayList<>();
        List<UUID> excludedSlots = new ArrayList<>();
        Map<TargetKey, List<Holding>> byKey = new TreeMap<>();
        for (Holding holding : holdings) {
            byKey.computeIfAbsent(holding.key(), key -> new ArrayList<>()).add(holding);
            if (holding.excluded()) {
                excludedSlots.add(holding.assetSlotId());
            } else {
                included.add(holding.valued());
            }
        }
        Summary summary = AssetValuation.summarize(included);
        boolean weightsAvailable = summary.status() == CalculationStatus.COMPLETE;

        Map<TargetKey, Target> targetByKey = new TreeMap<>();
        if (targets != null) {
            for (Target target : targets) {
                targetByKey.put(target.key(), target);
                byKey.computeIfAbsent(target.key(), key -> new ArrayList<>());
            }
        }

        List<Item> items = new ArrayList<>();
        for (Map.Entry<TargetKey, List<Holding>> entry : byKey.entrySet()) {
            List<Holding> members = entry.getValue();
            Target target = targetByKey.get(entry.getKey());
            BigDecimal targetWeight = targets == null
                    ? null
                    : DecimalPolicy.toWeightScale(target == null ? BigDecimal.ZERO : target.weightPct());
            BigDecimal tolerance = targets == null
                    ? null
                    : DecimalPolicy.toWeightScale(
                            target != null && target.tolerancePp() != null ? target.tolerancePp() : defaultTolerancePp);

            boolean excluded = !members.isEmpty() && members.stream().allMatch(Holding::excluded);
            BigDecimal value = BigDecimal.ZERO;
            boolean valueKnown = true;
            Freshness freshness = Freshness.FRESH;
            for (Holding member : members) {
                if (member.excluded()) {
                    continue;
                }
                if (member.valued().valueKrw() == null) {
                    valueKnown = false;
                } else {
                    value = value.add(member.valued().valueKrw());
                }
                if (member.valued().freshness().ordinal() > freshness.ordinal()) {
                    freshness = member.valued().freshness();
                }
            }

            if (excluded) {
                // 지원하지 않는 종목: 금액도 비중도 없다. 분모에서 빠졌다.
                items.add(new Item(entry.getKey(), null, targetWeight, null, null, tolerance, DriftState.NOT_CALCULABLE));
                continue;
            }
            BigDecimal itemValue = valueKnown ? DecimalPolicy.toAmountScale(value) : null;
            if (!weightsAvailable || itemValue == null) {
                items.add(new Item(
                        entry.getKey(), itemValue, targetWeight, null, null, tolerance, DriftState.NOT_CALCULABLE));
                continue;
            }
            BigDecimal currentWeight = DecimalPolicy.toWeightScale(
                    DecimalPolicy.divide(itemValue, summary.totalValueKrw()).multiply(PlanTargets.HUNDRED));
            if (targetWeight == null) {
                items.add(new Item(
                        entry.getKey(), itemValue, null, currentWeight, null, null, DriftState.NOT_CALCULABLE));
                continue;
            }
            BigDecimal drift = currentWeight.subtract(targetWeight);
            DriftState state;
            if (freshness != Freshness.FRESH) {
                state = DriftState.UNVERIFIED;
            } else {
                // 경계값(abs == 허용폭)은 허용 범위 안이다.
                state = drift.abs().compareTo(tolerance) > 0 ? DriftState.OUT_OF_BAND : DriftState.IN_BAND;
            }
            items.add(new Item(entry.getKey(), itemValue, targetWeight, currentWeight, drift, tolerance, state));
        }
        return new Result(
                summary.totalValueKrw(),
                summary.knownValueKrw(),
                summary.status(),
                summary.freshness(),
                summary.priceSource(),
                summary.unknownAssetSlotIds(),
                List.copyOf(excludedSlots),
                List.copyOf(items));
    }
}
