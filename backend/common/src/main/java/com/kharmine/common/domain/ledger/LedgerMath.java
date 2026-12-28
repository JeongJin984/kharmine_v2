package com.kharmine.common.domain.ledger;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 원장 계산 (SPEC 6장, INV-08·09·14). 보유 수량·현금은 "최신 리비전이고 삭제되지 않은 거래"의 효과를 더한 값이다.
 * 더하는 순서와 무관하다. 모든 값은 Decimal이고 저장 scale(10자리)로 맞춘다.
 */
public final class LedgerMath {

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    /** 종목 슬롯의 합계. 평균 단가는 단가가 입력된 취득(OPENING·BUY)만으로 계산하고, 하나라도 없으면 null. */
    public record SecurityHolding(BigDecimal quantity, BigDecimal averageCost, LocalDate lastEntryDate) {
    }

    public record CashHolding(BigDecimal amount, LocalDate lastEntryDate) {
    }

    private LedgerMath() {
    }

    /** 이 거래가 종목 수량에 주는 효과(부호 있음). 종목과 무관하면 0. */
    public static BigDecimal securityDelta(LedgerLine line) {
        if (line.instrumentId() == null || line.quantity() == null) {
            return ZERO;
        }
        return switch (line.type()) {
            case OPENING_POSITION, BUY, ADJUSTMENT -> line.quantity();
            case SELL -> line.quantity().negate();
            default -> ZERO;
        };
    }

    /** 이 거래가 그 통화의 현금에 주는 효과(부호 있음). */
    public static BigDecimal cashDelta(LedgerLine line) {
        return switch (line.type()) {
            case BUY -> line.affectsCash() ? gross(line).add(costs(line)).negate() : ZERO;
            case SELL -> line.affectsCash() ? gross(line).subtract(costs(line)) : ZERO;
            case CASH_IN, DIVIDEND -> nz(line.cashAmount());
            case CASH_OUT, FEE, TAX -> nz(line.cashAmount()).negate();
            case ADJUSTMENT -> line.instrumentId() == null ? nz(line.cashAmount()) : ZERO;
            case OPENING_POSITION -> ZERO;
        };
    }

    /**
     * 보유 수량과 이동평균 단가 (ADR 0025). 수량은 순서와 상관없는 합계고, 단가는 날짜순으로 계산한다.
     * 살 때 남은 수량과 섞고, 팔 때는 그대로 두고, 다 팔면 비운다. V0083이 같은 규칙을 SQL로 쓴다.
     *
     * @param lines 같은 날짜 안에서는 입력한 순서여야 한다
     */
    public static SecurityHolding foldSecurity(Collection<LedgerLine> lines) {
        BigDecimal quantity = ZERO;
        BigDecimal averageCost = null;
        LocalDate last = null;
        for (LedgerLine line : lines.stream().sorted(Comparator.comparing(LedgerLine::tradeDate)).toList()) {
            BigDecimal delta = securityDelta(line);
            if (line.type() == EntryType.OPENING_POSITION || line.type() == EntryType.BUY) {
                averageCost = mixCost(quantity, averageCost, delta, line.unitPrice());
            }
            quantity = quantity.add(delta);
            if (quantity.signum() <= 0) {
                averageCost = null;
            }
            last = later(last, line.tradeDate());
        }
        return new SecurityHolding(DecimalPolicy.toAmountScale(quantity), averageCost, last);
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

    public static CashHolding foldCash(Collection<LedgerLine> lines) {
        BigDecimal amount = ZERO;
        LocalDate last = null;
        for (LedgerLine line : lines) {
            BigDecimal delta = cashDelta(line);
            amount = amount.add(delta);
            if (delta.signum() != 0 || line.type() == EntryType.ADJUSTMENT) {
                last = later(last, line.tradeDate());
            }
        }
        return new CashHolding(DecimalPolicy.toAmountScale(amount), last);
    }

    /**
     * 입력 검증. 유형별 필수 항목, 양수·음수 규칙, 미래 날짜 금지, 소수 수량 허용 여부.
     *
     * @param instrumentCurrency 종목이 있으면 그 종목의 상장 통화, 없으면 null
     * @param today 서비스 날짜(Asia/Seoul) 기준 오늘
     */
    public static void validateInput(
            LedgerLine line, boolean fractionalAllowed, String instrumentCurrency, LocalDate today) {
        require(line.type() != null, "entryType", "거래 유형을 선택해 주세요.");
        require(line.tradeDate() != null, "tradeDate", "날짜를 입력해 주세요.");
        require(!line.tradeDate().isAfter(today), "tradeDate", "미래 날짜는 입력할 수 없습니다.");
        require(line.currency() != null && CURRENCY.matcher(line.currency()).matches(), "currency",
                "통화 코드는 영문 대문자 3자여야 합니다.");
        require(line.note() == null || line.note().length() <= 200, "note", "메모는 200자까지 입력할 수 있습니다.");

        EntryType type = line.type();
        if (type.instrumentRequired()) {
            require(line.instrumentId() != null, "instrumentId", "종목을 선택해 주세요.");
        }
        if (type == EntryType.CASH_IN || type == EntryType.CASH_OUT || type == EntryType.FEE || type == EntryType.TAX) {
            require(line.instrumentId() == null, "instrumentId", "이 거래 유형에는 종목을 지정하지 않습니다.");
        }
        if (line.instrumentId() != null) {
            require(instrumentCurrency != null && instrumentCurrency.equals(line.currency()), "currency",
                    "통화는 종목의 상장 통화와 같아야 합니다.");
        }
        if (type.quantityRequired()) {
            requirePositive(line.quantity(), "quantity", "수량은 0보다 커야 합니다.");
            requireWholeUnlessFractional(line.quantity(), fractionalAllowed);
            if (type != EntryType.OPENING_POSITION) {
                requireNotNegative(line.unitPrice(), true, "unitPrice", "단가를 0 이상으로 입력해 주세요.");
            } else {
                requireNotNegative(line.unitPrice(), false, "unitPrice", "평균 단가는 0 이상이어야 합니다.");
            }
            requireNotNegative(line.feeAmount(), false, "feeAmount", "수수료는 0 이상이어야 합니다.");
            requireNotNegative(line.taxAmount(), false, "taxAmount", "세금은 0 이상이어야 합니다.");
        }
        if (type.cashAmountRequired()) {
            requirePositive(line.cashAmount(), "cashAmount", "금액은 0보다 커야 합니다.");
        }
        if (type == EntryType.ADJUSTMENT) {
            require(line.adjustmentTarget() != null, "adjustmentTarget", "맞출 값을 입력해 주세요.");
            require(line.note() != null && !line.note().isBlank(), "note", "보유 맞추기는 사유를 입력해 주세요.");
            if (line.instrumentId() != null) {
                require(line.adjustmentTarget().signum() >= 0, "adjustmentTarget", "수량은 0 이상이어야 합니다.");
                requireWholeUnlessFractional(line.adjustmentTarget(), fractionalAllowed);
            }
            fits(line.adjustmentTarget(), "adjustmentTarget");
        }
    }

    /** 결과 수량이 음수면 거부한다 (SPEC 6장 음수 방지). */
    public static void requireNonNegativeQuantity(BigDecimal resultingQuantity) {
        if (resultingQuantity.signum() < 0) {
            throw new DomainException(
                    ErrorCode.NEGATIVE_HOLDING,
                    "보유 수량보다 많이 줄일 수 없습니다.",
                    Map.of("resultingQuantity", resultingQuantity.toPlainString()));
        }
    }

    /**
     * 현금을 0 아래로 더 줄이는 변경이면 모자란 금액, 아니면 null (SPEC 6장, ADR 0021).
     * 예전에 저장된 음수 현금은 늘리는 입력이면 아직 음수여도 받는다.
     */
    public static BigDecimal cashShortfall(BigDecimal before, BigDecimal after) {
        return after.signum() < 0 && after.compareTo(before) < 0 ? after.negate() : null;
    }

    public static void requireNoCashShortfall(BigDecimal before, BigDecimal after, String currency) {
        BigDecimal shortfall = cashShortfall(before, after);
        if (shortfall != null) {
            throw new DomainException(
                    ErrorCode.NEGATIVE_CASH,
                    "현금이 부족해 저장할 수 없습니다. 입금을 먼저 기록해 주세요.",
                    Map.of("shortfall", shortfall.toPlainString(), "currency", currency));
        }
    }

    /** 수량 × 단가. 단가가 없으면 null. */
    public static BigDecimal tradeAmount(LedgerLine line) {
        return line.quantity() == null || line.unitPrice() == null ? null : DecimalPolicy.toAmountScale(gross(line));
    }

    private static BigDecimal gross(LedgerLine line) {
        return nz(line.quantity()).multiply(nz(line.unitPrice()));
    }

    private static BigDecimal costs(LedgerLine line) {
        return nz(line.feeAmount()).add(nz(line.taxAmount()));
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? ZERO : value;
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return a == null || (b != null && b.isAfter(a)) ? b : a;
    }

    private static void requirePositive(BigDecimal value, String field, String message) {
        require(value != null && value.signum() > 0, field, message);
        fits(value, field);
    }

    private static void requireNotNegative(BigDecimal value, boolean required, String field, String message) {
        if (value == null) {
            require(!required, field, message);
            return;
        }
        require(value.signum() >= 0, field, message);
        fits(value, field);
    }

    private static void requireWholeUnlessFractional(BigDecimal quantity, boolean fractionalAllowed) {
        if (!fractionalAllowed) {
            require(quantity.stripTrailingZeros().scale() <= 0, "quantity", "이 종목은 소수 수량을 입력할 수 없습니다.");
        }
    }

    /** DECIMAL(28,10)에 정확히 들어가는 값만 받는다(잘라서 저장하지 않는다). */
    private static void fits(BigDecimal value, String field) {
        BigDecimal stripped = value.stripTrailingZeros();
        boolean ok = stripped.scale() <= DecimalPolicy.AMOUNT_SCALE
                && stripped.precision() - stripped.scale() <= DecimalPolicy.AMOUNT_PRECISION - DecimalPolicy.AMOUNT_SCALE;
        require(ok, field, "숫자가 너무 크거나 소수 자릿수가 너무 많습니다(소수 10자리까지).");
    }

    private static void require(boolean condition, String field, String message) {
        if (!condition) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
        }
    }
}
