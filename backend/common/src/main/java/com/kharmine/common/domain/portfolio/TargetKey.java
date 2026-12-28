package com.kharmine.common.domain.portfolio;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.SlotKind;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 목표·평가 항목의 키 (SPEC 8장): {@code SECURITY:{instrumentId}} 또는 {@code CASH:{currency}}.
 * 여러 계좌의 같은 종목은 한 항목으로 합치고, 현금은 통화별로 따로 본다.
 */
public record TargetKey(SlotKind kind, UUID instrumentId, String currency) implements Comparable<TargetKey> {

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    public static TargetKey security(UUID instrumentId) {
        return new TargetKey(SlotKind.SECURITY, instrumentId, null);
    }

    public static TargetKey cash(String currency) {
        return new TargetKey(SlotKind.CASH, null, currency);
    }

    public static TargetKey parse(String text) {
        try {
            if (text != null && text.startsWith("SECURITY:")) {
                return security(UUID.fromString(text.substring("SECURITY:".length())));
            }
            if (text != null && text.startsWith("CASH:") && CURRENCY.matcher(text.substring(5)).matches()) {
                return cash(text.substring(5));
            }
        } catch (IllegalArgumentException e) {
            // 아래에서 같은 오류로 처리한다.
        }
        throw new DomainException(
                ErrorCode.INVALID_REQUEST, "목표 항목 키가 올바르지 않습니다.", Map.of("field", "targets.key"));
    }

    public String text() {
        return kind == SlotKind.SECURITY ? "SECURITY:" + instrumentId : "CASH:" + currency;
    }

    @Override
    public int compareTo(TargetKey other) {
        return text().compareTo(other.text());
    }

    @Override
    public String toString() {
        return text();
    }
}
