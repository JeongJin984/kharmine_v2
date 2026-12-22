package com.kharmine.common.domain.portfolio;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 목표 비중 검증 (SPEC 8장). 각 값은 0~100이고 소수 6자리까지, 키는 고유해야 한다.
 * 초안은 합계가 100이 아니어도 저장되지만, 발행은 합계가 정확히 100.000000이어야 한다(INV-15, 오차 없음).
 */
public final class PlanTargets {

    public static final BigDecimal HUNDRED = new BigDecimal("100");
    public static final BigDecimal DEFAULT_TOLERANCE_PP = new BigDecimal("3");
    public static final int MAX_TARGETS = 200;

    /** {@code tolerancePp}가 null이면 계획의 기본 허용 이탈폭을 쓴다. */
    public record Target(TargetKey key, BigDecimal weightPct, BigDecimal tolerancePp) {
    }

    private PlanTargets() {
    }

    public static void validateDraft(List<Target> targets, BigDecimal defaultTolerancePp) {
        if (targets == null || targets.size() > MAX_TARGETS) {
            throw invalid("targets", "목표 항목은 " + MAX_TARGETS + "개까지 둘 수 있습니다.");
        }
        percent(defaultTolerancePp, "defaultTolerancePp", "허용 이탈폭은 0~100 사이여야 합니다.");
        Set<TargetKey> seen = new HashSet<>();
        for (Target target : targets) {
            if (target.key() == null || !seen.add(target.key())) {
                throw invalid("targets.key", "같은 항목을 두 번 넣을 수 없습니다.");
            }
            percent(target.weightPct(), "targets.targetWeightPct", "목표 비중은 0~100 사이, 소수 6자리까지입니다.");
            if (target.tolerancePp() != null) {
                percent(target.tolerancePp(), "targets.tolerancePp", "허용 이탈폭은 0~100 사이, 소수 6자리까지입니다.");
            }
        }
    }

    public static BigDecimal sum(List<Target> targets) {
        return targets.stream().map(Target::weightPct).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** 발행 전 검증. 합계가 정확히 100이 아니면 422. */
    public static void requirePublishable(List<Target> targets, BigDecimal defaultTolerancePp) {
        validateDraft(targets, defaultTolerancePp);
        BigDecimal sum = sum(targets);
        if (sum.compareTo(HUNDRED) != 0) {
            throw new DomainException(
                    ErrorCode.TARGET_WEIGHT_SUM_INVALID,
                    "목표 비중의 합계는 100%여야 합니다.",
                    Map.of("sum", DecimalPolicy.toWeightScale(sum).toPlainString()));
        }
    }

    private static void percent(BigDecimal value, String field, String message) {
        if (value == null
                || value.signum() < 0
                || value.compareTo(HUNDRED) > 0
                || value.stripTrailingZeros().scale() > DecimalPolicy.WEIGHT_SCALE) {
            throw invalid(field, message);
        }
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
