package com.kharmine.common.domain.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** AT-128·132 장 마감 기준 (SPEC 9장, ADR 0041). */
class MarketCloseTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);

    @Test
    @DisplayName("AT-128 국내는 15:30(한국), 미국은 16:00(미 동부) 마감 30분 뒤부터 그날 종가가 확정이다")
    void settledAfterEachMarketCloses() {
        // 국내: 12-30 16:00 KST = 07:00Z
        assertThat(MarketClose.settled("XKRX", DAY, Instant.parse("2026-12-30T06:59:59Z"))).isFalse();
        assertThat(MarketClose.settled("XKRX", DAY, Instant.parse("2026-12-30T07:00:00Z"))).isTrue();
        // 미국(겨울, UTC-5): 12-30 16:30 ET = 21:30Z = 한국 12-31 06:30
        assertThat(MarketClose.settled("XNAS", DAY, Instant.parse("2026-12-30T21:29:59Z"))).isFalse();
        assertThat(MarketClose.settled("XNYS", DAY, Instant.parse("2026-12-30T21:30:00Z"))).isTrue();
        // 미국(서머타임, UTC-4): 07-01 16:30 ET = 20:30Z
        assertThat(MarketClose.settled("XNAS", LocalDate.of(2026, 7, 1), Instant.parse("2026-07-01T20:30:00Z")))
                .isTrue();
        assertThat(MarketClose.settled("XNAS", LocalDate.of(2026, 7, 1), Instant.parse("2026-07-01T20:29:59Z")))
                .isFalse();
    }

    @Test
    @DisplayName("AT-132 그래프에 나오는 마지막 날은 미국 장 마감 30분 뒤에 넘어간다")
    void lastSettledDateFollowsTheLatestClose() {
        assertThat(MarketClose.lastSettledDate(Instant.parse("2026-12-30T21:29:59Z"))).isEqualTo(DAY.minusDays(1));
        assertThat(MarketClose.lastSettledDate(Instant.parse("2026-12-30T21:30:00Z"))).isEqualTo(DAY);
        // 한국 12-31 오전 9시(= 00:00Z)에는 12-30까지다.
        assertThat(MarketClose.lastSettledDate(Instant.parse("2026-12-31T00:00:00Z"))).isEqualTo(DAY);
        // AT-135 국장은 국내 장이 끝나면 당일까지다(12-31 16:00 한국 = 07:00Z). 종합은 그때도 전날까지다.
        assertThat(MarketClose.lastSettledDate("XKRX", Instant.parse("2026-12-31T06:59:59Z"))).isEqualTo(DAY);
        assertThat(MarketClose.lastSettledDate("XKRX", Instant.parse("2026-12-31T07:00:00Z")))
                .isEqualTo(DAY.plusDays(1));
        assertThat(MarketClose.lastSettledDate(Instant.parse("2026-12-31T07:00:00Z"))).isEqualTo(DAY);
        assertThat(MarketClose.lastSettledDate("XNYS", Instant.parse("2026-12-31T07:00:00Z"))).isEqualTo(DAY);
    }
}
