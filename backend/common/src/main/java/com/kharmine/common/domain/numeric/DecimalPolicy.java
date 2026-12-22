package com.kharmine.common.domain.numeric;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * 금액·수량·환율·비중 계산의 scale·반올림 규칙 (ARCH 4장, DB 1장).
 *
 * <p>중간 나눗셈은 소수점 18자리 HALF_EVEN으로 하고, 저장할 때만 컬럼 scale로 반올림한다.
 * 표시용으로 반올림한 값을 다시 계산에 쓰지 않는다.
 */
public final class DecimalPolicy {

    /** 금액·수량·가격: DECIMAL(28,10). */
    public static final int AMOUNT_PRECISION = 28;
    public static final int AMOUNT_SCALE = 10;

    /** 환율: DECIMAL(28,12). */
    public static final int FX_RATE_PRECISION = 28;
    public static final int FX_RATE_SCALE = 12;

    /** 비중·이탈폭: DECIMAL(9,6). */
    public static final int WEIGHT_PRECISION = 9;
    public static final int WEIGHT_SCALE = 6;

    /** 중간 나눗셈 scale. */
    public static final int INTERMEDIATE_SCALE = 18;

    public static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;

    private DecimalPolicy() {
    }

    /** 중간 계산용 나눗셈. 0으로 나누면 값을 지어내지 않고 예외를 던진다. */
    public static BigDecimal divide(BigDecimal dividend, BigDecimal divisor) {
        Objects.requireNonNull(dividend, "dividend");
        Objects.requireNonNull(divisor, "divisor");
        if (divisor.signum() == 0) {
            throw new ArithmeticException("division by zero");
        }
        return dividend.divide(divisor, INTERMEDIATE_SCALE, ROUNDING);
    }

    public static BigDecimal toAmountScale(BigDecimal value) {
        return toColumn(value, AMOUNT_PRECISION, AMOUNT_SCALE);
    }

    public static BigDecimal toFxRateScale(BigDecimal value) {
        return toColumn(value, FX_RATE_PRECISION, FX_RATE_SCALE);
    }

    public static BigDecimal toWeightScale(BigDecimal value) {
        return toColumn(value, WEIGHT_PRECISION, WEIGHT_SCALE);
    }

    private static BigDecimal toColumn(BigDecimal value, int precision, int scale) {
        Objects.requireNonNull(value, "value");
        BigDecimal rounded = value.setScale(scale, ROUNDING);
        if (rounded.precision() > precision) {
            // 컬럼에 안 들어가는 값을 잘라서 저장하지 않는다.
            throw new ArithmeticException("value exceeds DECIMAL(" + precision + "," + scale + ")");
        }
        return rounded;
    }
}
