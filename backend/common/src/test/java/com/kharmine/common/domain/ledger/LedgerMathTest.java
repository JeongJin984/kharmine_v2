package com.kharmine.common.domain.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 원장 계산 단위 테스트 (SPEC 6장, TEST 3장 fixture, INV-08·09·14). */
class LedgerMathTest {

    private static final UUID X = UUID.randomUUID();
    private static final LocalDate DAY = LocalDate.parse("2026-12-01");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-21");

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static LedgerLine trade(EntryType type, String quantity, String price, boolean affectsCash) {
        return new LedgerLine(type, DAY, X, "KRW", d(quantity), price == null ? null : d(price), null, null, null,
                affectsCash, null, null);
    }

    private static LedgerLine cash(EntryType type, String amount) {
        return new LedgerLine(type, DAY, null, "KRW", null, null, null, null, d(amount), false, null, null);
    }

    @Test
    void fixtureAccountOneEndsWithNinetySharesAndZeroCash() {
        // 계좌1: CASH_IN 6,500,000 → BUY X 90×50,000 → BUY Z 20×100,000 → 현금 0
        List<LedgerLine> lines = List.of(
                cash(EntryType.CASH_IN, "6500000"),
                trade(EntryType.BUY, "90", "50000", true),
                new LedgerLine(EntryType.BUY, DAY, UUID.randomUUID(), "KRW", d("20"), d("100000"), null, null, null,
                        true, null, null));

        assertThat(LedgerMath.foldCash(lines).amount()).isEqualByComparingTo("0");
        assertThat(LedgerMath.foldSecurity(List.of(lines.get(1))).quantity()).isEqualByComparingTo("90");
        assertThat(LedgerMath.foldSecurity(List.of(lines.get(1))).averageCost()).isEqualByComparingTo("50000");
    }

    @Test
    void eachTypeHasTheExpectedCashEffect() {
        LedgerLine buyWithCosts = new LedgerLine(
                EntryType.BUY, DAY, X, "KRW", d("10"), d("1000"), d("15"), d("5"), null, true, null, null);
        LedgerLine sellWithCosts = new LedgerLine(
                EntryType.SELL, DAY, X, "KRW", d("4"), d("1500"), d("10"), d("20"), null, true, null, null);
        assertThat(LedgerMath.cashDelta(buyWithCosts)).isEqualByComparingTo("-10020");
        assertThat(LedgerMath.cashDelta(sellWithCosts)).isEqualByComparingTo("5970");
        assertThat(LedgerMath.cashDelta(trade(EntryType.BUY, "10", "1000", false))).isEqualByComparingTo("0");
        assertThat(LedgerMath.cashDelta(trade(EntryType.OPENING_POSITION, "10", "1000", true))).isEqualByComparingTo("0");
        assertThat(LedgerMath.cashDelta(cash(EntryType.CASH_IN, "7"))).isEqualByComparingTo("7");
        assertThat(LedgerMath.cashDelta(cash(EntryType.CASH_OUT, "7"))).isEqualByComparingTo("-7");
        assertThat(LedgerMath.cashDelta(cash(EntryType.FEE, "7"))).isEqualByComparingTo("-7");
        assertThat(LedgerMath.cashDelta(cash(EntryType.TAX, "7"))).isEqualByComparingTo("-7");
        LedgerLine dividend =
                new LedgerLine(EntryType.DIVIDEND, DAY, X, "KRW", null, null, null, null, d("300"), false, null, null);
        assertThat(LedgerMath.cashDelta(dividend)).isEqualByComparingTo("300");
        assertThat(LedgerMath.securityDelta(dividend)).isEqualByComparingTo("0");
        assertThat(LedgerMath.securityDelta(trade(EntryType.SELL, "4", "1", true))).isEqualByComparingTo("-4");
    }

    @Test
    void adjustmentCarriesASignedDifference() {
        LedgerLine target = new LedgerLine(
                EntryType.ADJUSTMENT, DAY, X, "KRW", null, null, null, null, null, false, d("100"), "맞춤");
        LedgerLine stored = target.withAdjustmentDelta(d("10"));
        assertThat(LedgerMath.securityDelta(stored)).isEqualByComparingTo("10");
        assertThat(LedgerMath.cashDelta(stored)).isEqualByComparingTo("0");

        LedgerLine cashTarget = new LedgerLine(
                EntryType.ADJUSTMENT, DAY, null, "KRW", null, null, null, null, null, false, d("500"), "맞춤");
        LedgerLine cashStored = cashTarget.withAdjustmentDelta(d("-25"));
        assertThat(LedgerMath.cashDelta(cashStored)).isEqualByComparingTo("-25");
        assertThat(LedgerMath.securityDelta(cashStored)).isEqualByComparingTo("0");
    }

    @Test
    void sumDoesNotDependOnOrder() {
        // 속성: 임의 순서로 더해도 보유는 같다(보유 = 최신 리비전 합계).
        Random random = new Random(20261221);
        for (int round = 0; round < 50; round++) {
            List<LedgerLine> lines = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                String quantity = Integer.toString(1 + random.nextInt(500));
                String price = Integer.toString(1 + random.nextInt(100_000)) + "." + random.nextInt(100);
                lines.add(switch (random.nextInt(4)) {
                    case 0 -> trade(EntryType.BUY, quantity, price, random.nextBoolean());
                    case 1 -> trade(EntryType.SELL, quantity, price, random.nextBoolean());
                    case 2 -> cash(EntryType.CASH_IN, price);
                    default -> cash(EntryType.FEE, price);
                });
            }
            BigDecimal quantity = LedgerMath.foldSecurity(lines).quantity();
            BigDecimal cashAmount = LedgerMath.foldCash(lines).amount();
            List<LedgerLine> shuffled = new ArrayList<>(lines);
            Collections.shuffle(shuffled, random);
            assertThat(LedgerMath.foldSecurity(shuffled).quantity()).isEqualByComparingTo(quantity);
            assertThat(LedgerMath.foldCash(shuffled).amount()).isEqualByComparingTo(cashAmount);
        }
    }

    @Test
    void averageCostIsTheMovingAverageOfWhatIsStillHeld() {
        LedgerLine buy100 = on("2026-01-01", EntryType.BUY, "10", "100");
        LedgerLine sellAll = on("2026-01-02", EntryType.SELL, "10", "150");
        LedgerLine sellHalf = on("2026-01-02", EntryType.SELL, "5", "150");
        LedgerLine buy200 = on("2026-01-03", EntryType.BUY, "10", "200");
        // 다 팔았다가 다시 사면 예전 단가가 섞이지 않는다.
        assertThat(cost(buy100, sellAll, buy200)).isEqualByComparingTo("200");
        // 팔아도 단가는 그대로고, 남은 5주와 새 5주만 섞는다.
        assertThat(cost(buy100, sellHalf)).isEqualByComparingTo("100");
        assertThat(cost(buy100, sellHalf, on("2026-01-03", EntryType.BUY, "5", "200"))).isEqualByComparingTo("150");
        // 입력한 순서가 아니라 날짜 순서다.
        assertThat(cost(buy200, sellAll, buy100)).isEqualByComparingTo("200");
        // 단가를 모르는 몫이 남아 있는 동안만 비운다.
        assertThat(cost(on("2026-01-01", EntryType.OPENING_POSITION, "10", null), sellHalf, buy200)).isNull();
        assertThat(cost(on("2026-01-01", EntryType.OPENING_POSITION, "10", null), sellAll, buy200))
                .isEqualByComparingTo("200");
        assertThat(cost(buy100, sellAll)).isNull();
    }

    private static BigDecimal cost(LedgerLine... lines) {
        return LedgerMath.foldSecurity(List.of(lines)).averageCost();
    }

    private static LedgerLine on(String date, EntryType type, String quantity, String price) {
        return new LedgerLine(type, java.time.LocalDate.parse(date), X, "KRW", d(quantity),
                price == null ? null : d(price), null, null, null, false, null, null);
    }

    @Test
    void averageCostNeedsEveryAcquisitionToBePriced() {
        assertThat(LedgerMath.foldSecurity(List.of(
                                trade(EntryType.OPENING_POSITION, "10", "100", false),
                                trade(EntryType.BUY, "30", "200", true)))
                        .averageCost())
                .isEqualByComparingTo("175");
        assertThat(LedgerMath.foldSecurity(List.of(
                                trade(EntryType.OPENING_POSITION, "10", null, false),
                                trade(EntryType.BUY, "30", "200", true)))
                        .averageCost())
                .isNull();
        assertThat(LedgerMath.foldSecurity(List.of()).quantity()).isEqualByComparingTo("0");
        assertThat(LedgerMath.foldSecurity(List.of()).averageCost()).isNull();
    }

    @Test
    void decimalArithmeticIsExact() {
        // 0.1 + 0.2 같은 이진 부동소수점 오차가 없어야 한다(INV-14).
        List<LedgerLine> lines = List.of(cash(EntryType.CASH_IN, "0.1"), cash(EntryType.CASH_IN, "0.2"));
        assertThat(LedgerMath.foldCash(lines).amount()).isEqualTo(d("0.3000000000"));
    }

    @Test
    void validationRejectsWhatTheLedgerCannotRepresent() {
        assertThatCode(() -> LedgerMath.validateInput(trade(EntryType.BUY, "1", "0", true), false, "KRW", TODAY))
                .doesNotThrowAnyException();
        assertInvalid(trade(EntryType.BUY, "1.5", "1", true), false, "quantity");
        assertThatCode(() -> LedgerMath.validateInput(trade(EntryType.BUY, "1.5", "1", true), true, "KRW", TODAY))
                .doesNotThrowAnyException();
        assertInvalid(trade(EntryType.BUY, "1", null, true), false, "unitPrice");
        assertInvalid(trade(EntryType.SELL, "-1", "1", true), false, "quantity");
        assertInvalid(trade(EntryType.BUY, "1", "0.12345678901", true), false, "unitPrice");
        assertInvalid(trade(EntryType.BUY, "1000000000000000000", "1", true), false, "quantity");
        assertInvalid(cash(EntryType.CASH_OUT, "0"), false, "cashAmount");
        LedgerLine future = new LedgerLine(
                EntryType.CASH_IN, TODAY.plusDays(1), null, "KRW", null, null, null, null, d("1"), false, null, null);
        assertInvalid(future, false, "tradeDate");
        // 오늘 날짜는 된다.
        LedgerLine today = new LedgerLine(
                EntryType.CASH_IN, TODAY, null, "KRW", null, null, null, null, d("1"), false, null, null);
        assertThatCode(() -> LedgerMath.validateInput(today, false, null, TODAY)).doesNotThrowAnyException();
    }

    @Test
    void negativeResultingQuantityIsRefusedWithItsOwnCode() {
        assertThatCode(() -> LedgerMath.requireNonNegativeQuantity(d("0"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> LedgerMath.requireNonNegativeQuantity(d("-0.0000000001")))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.NEGATIVE_HOLDING));
    }

    private static void assertInvalid(LedgerLine line, boolean fractionalAllowed, String field) {
        assertThatThrownBy(() -> LedgerMath.validateInput(
                        line, fractionalAllowed, line.instrumentId() == null ? null : "KRW", TODAY))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST);
                    assertThat(e.details()).containsEntry("field", field);
                });
    }
}
