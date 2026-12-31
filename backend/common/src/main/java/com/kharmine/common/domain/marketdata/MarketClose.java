package com.kharmine.common.domain.marketdata;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

/**
 * 시장별 장 마감 시각 (SPEC 9장 수익률 그래프, ADR 0041). 휴장일 달력은 없다: 종가가 있는 날이 거래일이다.
 * 마감 뒤 {@link #SETTLE} 동안은 아직 확정되지 않은 것으로 본다.
 */
public final class MarketClose {

    public static final Duration SETTLE = Duration.ofMinutes(30);

    private record Close(ZoneId zone, LocalTime time) {
    }

    private static final Close NEW_YORK = new Close(ZoneId.of("America/New_York"), LocalTime.of(16, 0));
    private static final Map<String, Close> BY_MIC = Map.of(
            "XKRX", new Close(ZoneId.of("Asia/Seoul"), LocalTime.of(15, 30)), "XNAS", NEW_YORK, "XNYS", NEW_YORK);
    /** 모르는 시장은 가장 늦게 끝나는 시장과 같이 본다. */
    private static final Close LATEST = NEW_YORK;

    private MarketClose() {
    }

    /** 그 시장의 {@code tradeDate} 장이 끝나 종가가 확정됐는지. */
    public static boolean settled(String mic, LocalDate tradeDate, Instant now) {
        return !now.isBefore(settledAt(BY_MIC.getOrDefault(mic, LATEST), tradeDate));
    }

    /** 모든 시장의 종가가 확정된 가장 최근 날짜. 종합 그래프는 이 날짜(전날)까지만 그린다. */
    public static LocalDate lastSettledDate(Instant now) {
        return lastSettledDate(LATEST, now);
    }

    /** 그 시장의 종가가 확정된 가장 최근 날짜. */
    public static LocalDate lastSettledDate(String mic, Instant now) {
        return lastSettledDate(BY_MIC.getOrDefault(mic, LATEST), now);
    }

    private static LocalDate lastSettledDate(Close close, Instant now) {
        LocalDate today = ZonedDateTime.ofInstant(now, close.zone()).toLocalDate();
        return now.isBefore(settledAt(close, today)) ? today.minusDays(1) : today;
    }

    private static Instant settledAt(Close close, LocalDate tradeDate) {
        return tradeDate.atTime(close.time()).atZone(close.zone()).toInstant().plus(SETTLE);
    }
}
