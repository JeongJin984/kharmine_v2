package com.kharmine.common.domain.numeric;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class DecimalPolicyTest {

    @Test
    void divideUsesEighteenDigitsHalfEven() {
        assertThat(DecimalPolicy.divide(new BigDecimal("1"), new BigDecimal("3")))
                .isEqualTo(new BigDecimal("0.333333333333333333"));
        assertThat(DecimalPolicy.divide(new BigDecimal("2"), new BigDecimal("3")))
                .isEqualTo(new BigDecimal("0.666666666666666667"));
    }

    @Test
    void divideByZeroIsNotTurnedIntoAValue() {
        assertThatThrownBy(() -> DecimalPolicy.divide(BigDecimal.ONE, BigDecimal.ZERO))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void columnScalesRoundHalfEvenOnlyAtTheEnd() {
        // 동률은 짝수 쪽으로.
        assertThat(DecimalPolicy.toWeightScale(new BigDecimal("45.0000005"))).isEqualTo(new BigDecimal("45.000000"));
        assertThat(DecimalPolicy.toWeightScale(new BigDecimal("45.0000015"))).isEqualTo(new BigDecimal("45.000002"));
        assertThat(DecimalPolicy.toAmountScale(new BigDecimal("4500000"))).isEqualTo(new BigDecimal("4500000.0000000000"));
        assertThat(DecimalPolicy.toFxRateScale(new BigDecimal("1400.1234567890125")))
                .isEqualTo(new BigDecimal("1400.123456789012"));
    }

    @Test
    void fixtureWeightIsExact() {
        // TEST 3장: X 4,500,000 / 총 10,000,000 = 45%.
        BigDecimal ratio = DecimalPolicy.divide(new BigDecimal("4500000"), new BigDecimal("10000000"));
        assertThat(DecimalPolicy.toWeightScale(ratio.multiply(new BigDecimal("100"))))
                .isEqualTo(new BigDecimal("45.000000"));
    }

    @Test
    void valueThatDoesNotFitTheColumnIsRejected() {
        assertThatThrownBy(() -> DecimalPolicy.toWeightScale(new BigDecimal("1000")))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> DecimalPolicy.toAmountScale(new BigDecimal("1e18")))
                .isInstanceOf(ArithmeticException.class);
    }
}
