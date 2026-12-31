package com.kharmine.common.domain.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.portfolio.OwnedSeries.Holding;
import com.kharmine.common.domain.portfolio.OwnedSeries.Point;
import com.kharmine.common.domain.portfolio.OwnedSeries.Position;
import com.kharmine.common.domain.portfolio.OwnedSeries.Result;
import com.kharmine.common.domain.portfolio.ReturnSeries.Bar;
import com.kharmine.common.domain.portfolio.ReturnSeries.Interval;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** AT-136 매입가 기준 수익률·수익금 (SPEC 9장, ADR 0041). 기대값은 손으로 계산했다. */
class OwnedSeriesTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 2);

    private static NavigableMap<LocalDate, Bar> closes(String... prices) {
        NavigableMap<LocalDate, Bar> map = new TreeMap<>();
        for (int i = 0; i < prices.length; i++) {
            map.put(MON.plusDays(i), Bar.closeOnly(new BigDecimal(prices[i])));
        }
        return map;
    }

    private static Holding holding(String quantity, String cost, String realized) {
        return new Holding(new BigDecimal(quantity), cost == null ? null : new BigDecimal(cost), new BigDecimal(realized));
    }

    private static Position<String> position(
            String key, String fx, NavigableMap<LocalDate, Bar> bars, Function<LocalDate, Holding> held) {
        return new Position<>(key, fx == null ? null : new BigDecimal(fx), bars, held);
    }

    @Test
    @DisplayName("AT-136 비싸게 더 사면 수익률은 내려가고 수익금은 그대로다")
    void buyingMoreAtAHigherPriceDilutesTheReturn() {
        // 월: 100원에 10주, 종가 100 → 0%. 화: 종가 150 → +50%, 수익금 +500.
        // 수: 150원에 90주를 더 삼(평균 145) → 종가 150, 수익률 500 / 14500 = +3.4483%, 수익금은 그대로 +500.
        // 목: 종가 165 → (165 − 145) × 100 = +2000, 2000 / 14500 = +13.7931%.
        Function<LocalDate, Holding> held = day -> day.isBefore(MON.plusDays(2))
                ? holding("10", "100", "0") : holding("100", "145", "0");
        Result<String> result = OwnedSeries.calculate(
                List.of(position("A", "1", closes("100", "150", "150", "165"), held)), MON, MON.plusDays(3),
                Interval.DAY);

        assertThat(result.points()).extracting(Point::returnPct, Point::profit).containsExactly(
                org.assertj.core.groups.Tuple.tuple(new BigDecimal("0.0000"), new BigDecimal("0.0000")),
                org.assertj.core.groups.Tuple.tuple(new BigDecimal("50.0000"), new BigDecimal("500.0000")),
                org.assertj.core.groups.Tuple.tuple(new BigDecimal("3.4483"), new BigDecimal("500.0000")),
                org.assertj.core.groups.Tuple.tuple(new BigDecimal("13.7931"), new BigDecimal("2000.0000")));
        // 막대: 그 기간의 변화. 산 날은 수익률만 −46.55%p 움직이고 수익금 변화는 0이다.
        assertThat(result.points().get(2).returnChangePp()).isEqualByComparingTo("-46.5517");
        assertThat(result.points().get(2).profitChange()).isEqualByComparingTo("0");
        assertThat(result.points().get(3).profitChange()).isEqualByComparingTo("1500");
    }

    @Test
    @DisplayName("AT-136 팔면 확정 손익이 수익금에 남고, 다 팔면 수익률은 0이다")
    void realizedProfitStaysInTheAmount() {
        // 100원에 10주. 화: 종가 150. 수: 150원에 6주를 팔아 확정 +300, 남은 4주 평가 +200 → 수익금 500.
        // 목: 나머지도 160원에 팔아 확정 +540, 보유 없음.
        Function<LocalDate, Holding> held = day -> day.isBefore(MON.plusDays(2)) ? holding("10", "100", "0")
                : day.isBefore(MON.plusDays(3)) ? holding("4", "100", "300") : holding("0", null, "540");
        List<Point> points = OwnedSeries.calculate(
                List.of(position("A", "1", closes("100", "150", "150", "160"), held)), MON.plusDays(1),
                MON.plusDays(3), Interval.DAY).points();

        assertThat(points).extracting(Point::unrealized, Point::realized, Point::profit, Point::returnPct)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("500.0000"), new BigDecimal("0.0000"),
                                new BigDecimal("500.0000"), new BigDecimal("50.0000")),
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("200.0000"), new BigDecimal("300.0000"),
                                new BigDecimal("500.0000"), new BigDecimal("50.0000")),
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("0.0000"), new BigDecimal("540.0000"),
                                new BigDecimal("540.0000"), new BigDecimal("0.0000")));
        // 조회 구간 앞(월요일)의 값이 있으므로 첫 점의 변화는 월요일 대비다.
        assertThat(points.getFirst().profitChange()).isEqualByComparingTo("500");
        assertThat(points.getFirst().returnChangePp()).isEqualByComparingTo("50");
    }

    @Test
    @DisplayName("AT-136 환율로 합치고, 단가·종가·환율을 모르는 보유분은 뺀다. 주별은 마지막 날의 값이다")
    void mixedCurrenciesAndUnknowns() {
        // A 10주 @100 → 110 (원화, +100). B 2주 @20달러 → 25달러, 환율 1000 (+10000). 매입액 1000 + 40000.
        Result<String> result = OwnedSeries.calculate(
                List.of(position("A", "1", closes("100", "110"), day -> holding("10", "100", "0")),
                        position("B", "1000", closes("20", "25"), day -> holding("2", "20", "0")),
                        position("NOCOST", "1", closes("5", "50"), day -> holding("10", null, "0")),
                        position("NOFX", null, closes("5", "50"), day -> holding("10", "5", "7"))),
                MON, MON.plusDays(1), Interval.WEEK);

        Point week = result.points().getFirst();
        assertThat(result.points()).hasSize(1);
        assertThat(week.date()).isEqualTo(MON.plusDays(1));
        assertThat(week.profit()).isEqualByComparingTo("10100");
        // 10100 / 41000 = 24.6341%
        assertThat(week.returnPct()).isEqualByComparingTo("24.6341");
        assertThat(result.excluded()).containsExactlyInAnyOrder("NOCOST", "NOFX");
    }
}
