package com.kharmine.common.domain.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.portfolio.ReturnSeries.Bar;
import com.kharmine.common.domain.portfolio.ReturnSeries.Interval;
import com.kharmine.common.domain.portfolio.ReturnSeries.Point;
import com.kharmine.common.domain.portfolio.ReturnSeries.Position;
import com.kharmine.common.domain.portfolio.ReturnSeries.Result;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** AT-127 수익률 그래프 계산 (SPEC 9장, ADR 0041). 기대값은 손으로 계산했다. */
class ReturnSeriesTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 2);

    private static NavigableMap<LocalDate, Bar> closes(Object... dayAndPrice) {
        NavigableMap<LocalDate, Bar> map = new TreeMap<>();
        for (int i = 0; i < dayAndPrice.length; i += 2) {
            map.put((LocalDate) dayAndPrice[i], Bar.closeOnly(new BigDecimal((String) dayAndPrice[i + 1])));
        }
        return map;
    }

    private static Bar bar(String open, String high, String low, String close) {
        return new Bar(new BigDecimal(open), new BigDecimal(high), new BigDecimal(low), new BigDecimal(close));
    }

    /** 기간 첫 날, 날짜, 기간 수익률, 누적(종가)만 견준다. */
    private static List<org.assertj.core.groups.Tuple> closesOf(Result<String> result) {
        return result.points().stream()
                .map(point -> org.assertj.core.groups.Tuple.tuple(
                        point.periodStart(), point.date(), point.returnPct(), point.cumulativeReturnPct()))
                .toList();
    }

    private static org.assertj.core.groups.Tuple point(LocalDate start, LocalDate date, String period, String total) {
        return org.assertj.core.groups.Tuple.tuple(start, date, new BigDecimal(period), new BigDecimal(total));
    }

    private static Function<LocalDate, BigDecimal> always(String quantity) {
        return day -> new BigDecimal(quantity);
    }

    private static Position<String> position(
            String key, String fx, NavigableMap<LocalDate, Bar> closes, Function<LocalDate, BigDecimal> held) {
        return new Position<>(key, fx == null ? null : new BigDecimal(fx), closes, held);
    }

    @Test
    @DisplayName("AT-127 하루 수익률은 앞 날 보유분의 종가 변화이고, 누적은 곱이다")
    void dailyReturnAndCumulative() {
        // A 10주: 100 → 110 → 99. B 5주(USD, 환율 1000): 20 → 20 → 22.
        // 화: (1100 + 100000) / (1000 + 100000) = 1.000990099 → +0.0990%
        // 수: (990 + 110000) / (1100 + 100000) = 1.097823937 → +9.7824%, 누적 1.098910891 → +9.8911%
        Result<String> result = ReturnSeries.calculate(
                List.of(position("A", "1", closes(MON, "100", MON.plusDays(1), "110", MON.plusDays(2), "99"),
                                always("10")),
                        position("B", "1000", closes(MON, "20", MON.plusDays(1), "20", MON.plusDays(2), "22"),
                                always("5"))),
                MON.plusDays(1), MON.plusDays(2), Interval.DAY);

        assertThat(result.excluded()).isEmpty();
        assertThat(closesOf(result)).containsExactly(
                point(MON.plusDays(1), MON.plusDays(1), "0.0990", "0.0990"),
                point(MON.plusDays(2), MON.plusDays(2), "9.7824", "9.8911"));
    }

    @Test
    @DisplayName("AT-127 그날 산 수량은 그날 수익률을 바꾸지 않고 다음 날부터 들어간다")
    void purchasesDoNotMoveTheReturn() {
        // 화요일에 10주 → 1000주로 늘렸다. 화요일 수익률은 여전히 +10%, 수요일은 1000주 기준 −10%.
        Function<LocalDate, BigDecimal> held =
                day -> day.isBefore(MON.plusDays(1)) ? BigDecimal.TEN : new BigDecimal("1000");
        NavigableMap<LocalDate, Bar> prices =
                closes(MON, "100", MON.plusDays(1), "110", MON.plusDays(2), "99");
        Result<String> grown = ReturnSeries.calculate(
                List.of(position("A", "1", prices, held)), MON.plusDays(1), MON.plusDays(2), Interval.DAY);
        Result<String> steady = ReturnSeries.calculate(
                List.of(position("A", "1", prices, always("10"))), MON.plusDays(1), MON.plusDays(2), Interval.DAY);

        assertThat(grown.points()).isEqualTo(steady.points());
        assertThat(grown.points()).extracting(Point::returnPct)
                .containsExactly(new BigDecimal("10.0000"), new BigDecimal("-10.0000"));
        assertThat(grown.points().getLast().cumulativeReturnPct()).isEqualByComparingTo("-1");
    }

    @Test
    @DisplayName("AT-127 휴장한 종목은 앞 종가를 그대로 쓰고, 담긴 종목이 모두 휴장이면 그날은 없다")
    void closedMarketsCarryThePreviousClose() {
        // A는 화요일 휴장. B만 20 → 22: (1000 + 110) / (1000 + 100) = 1.009090909 → +0.9091%
        Result<String> result = ReturnSeries.calculate(
                List.of(position("A", "1", closes(MON, "100", MON.plusDays(2), "100"), always("10")),
                        position("B", "1", closes(MON, "20", MON.plusDays(1), "22", MON.plusDays(2), "22"),
                                always("5"))),
                MON.plusDays(1), MON.plusDays(2), Interval.DAY);
        assertThat(result.points()).extracting(Point::date, Point::returnPct).containsExactly(
                org.assertj.core.groups.Tuple.tuple(MON.plusDays(1), new BigDecimal("0.9091")),
                org.assertj.core.groups.Tuple.tuple(MON.plusDays(2), new BigDecimal("0.0000")));

        // B를 들고 있지 않으면 화요일은 아무 종목도 거래되지 않은 날이다.
        Result<String> onlyA = ReturnSeries.calculate(
                List.of(position("A", "1", closes(MON, "100", MON.plusDays(2), "100"), always("10")),
                        position("B", "1", closes(MON, "20", MON.plusDays(1), "22"), always("0"))),
                MON.plusDays(1), MON.plusDays(2), Interval.DAY);
        assertThat(onlyA.points()).extracting(Point::date).containsExactly(MON.plusDays(2));
    }

    @Test
    @DisplayName("AT-127 종가나 환율을 모르는 종목은 0원으로 치지 않고 빼며, 담기 전의 날은 없다")
    void unknownValuesAreExcluded() {
        Result<String> result = ReturnSeries.calculate(
                List.of(position("A", "1", closes(MON, "100", MON.plusDays(1), "110"), always("10")),
                        position("NOFX", null, closes(MON, "5", MON.plusDays(1), "50"), always("10")),
                        position("NOCLOSE", "1", closes(MON.plusDays(1), "7"), always("10"))),
                MON.plusDays(1), MON.plusDays(1), Interval.DAY);
        assertThat(result.points()).extracting(Point::returnPct).containsExactly(new BigDecimal("10.0000"));
        assertThat(result.excluded()).containsExactlyInAnyOrder("NOFX", "NOCLOSE");

        Result<String> notHeldYet = ReturnSeries.calculate(
                List.of(position("A", "1", closes(MON, "100", MON.plusDays(1), "110"), always("0"))),
                MON.plusDays(1), MON.plusDays(1), Interval.DAY);
        assertThat(notHeldYet.points()).isEmpty();
        assertThat(notHeldYet.excluded()).isEmpty();
    }

    @Test
    @DisplayName("AT-127 주별·월별은 그 기간 하루 수익률의 곱이고, 날짜는 그 기간의 마지막 거래일이다")
    void weeklyAndMonthly() {
        // 금(10-30) 100 → 월(11-02) 110 → 금(11-06) 121 → 월(11-09) 108.9
        LocalDate friday = MON.minusDays(3);
        NavigableMap<LocalDate, Bar> prices =
                closes(friday.minusDays(1), "100", friday, "100", MON, "110", MON.plusDays(4), "121",
                        MON.plusDays(7), "108.9");
        List<Position<String>> positions = List.of(position("A", "1", prices, always("1")));

        Result<String> weekly = ReturnSeries.calculate(positions, friday, MON.plusDays(7), Interval.WEEK);
        assertThat(closesOf(weekly)).containsExactly(
                point(friday.minusDays(4), friday, "0.0000", "0.0000"),
                point(MON, MON.plusDays(4), "21.0000", "21.0000"),
                point(MON.plusDays(7), MON.plusDays(7), "-10.0000", "8.9000"));

        Result<String> monthly = ReturnSeries.calculate(positions, friday, MON.plusDays(7), Interval.MONTH);
        assertThat(closesOf(monthly)).containsExactly(
                point(LocalDate.of(2026, 10, 1), friday, "0.0000", "0.0000"),
                point(LocalDate.of(2026, 11, 1), MON.plusDays(7), "8.9000", "8.9000"));
    }

    @Test
    @DisplayName("AT-134 캔들: 시가·고가·저가는 앞 종가 대비 비율이고, 주별은 첫 시가·최고·최저·마지막 종가다")
    void candles() {
        // A 1주(앞 종가 100). 화: 시 102 고 108 저 99 종 105. 수: 시 105 고 110.25 저 94.5 종 94.5(전일 대비 −10%).
        NavigableMap<LocalDate, Bar> a = new TreeMap<>();
        a.put(MON, Bar.closeOnly(new BigDecimal("100")));
        a.put(MON.plusDays(1), bar("102", "108", "99", "105"));
        a.put(MON.plusDays(2), bar("105", "110.25", "94.5", "94.5"));
        List<Position<String>> positions = List.of(position("A", "1", a, always("1")));

        Result<String> daily = ReturnSeries.calculate(positions, MON.plusDays(1), MON.plusDays(2), Interval.DAY);
        Point tuesday = daily.points().get(0);
        assertThat(List.of(tuesday.openPct(), tuesday.highPct(), tuesday.lowPct(), tuesday.cumulativeReturnPct()))
                .containsExactly(new BigDecimal("2.0000"), new BigDecimal("8.0000"), new BigDecimal("-1.0000"),
                        new BigDecimal("5.0000"));
        // 수요일은 화요일 종가(누적 1.05) 위에 쌓는다: 시 1.05, 고 1.05 × 1.05 = 1.1025, 저·종 1.05 × 0.9 = 0.945.
        Point wednesday = daily.points().get(1);
        assertThat(List.of(wednesday.openPct(), wednesday.highPct(), wednesday.lowPct(),
                        wednesday.cumulativeReturnPct()))
                .containsExactly(new BigDecimal("5.0000"), new BigDecimal("10.2500"), new BigDecimal("-5.5000"),
                        new BigDecimal("-5.5000"));
        assertThat(wednesday.returnPct()).isEqualByComparingTo("-10");

        // 한 주로 묶으면 화요일 시가, 두 날 중 최고·최저, 수요일 종가.
        Point week = ReturnSeries.calculate(positions, MON.plusDays(1), MON.plusDays(2), Interval.WEEK)
                .points().getFirst();
        assertThat(List.of(week.openPct(), week.highPct(), week.lowPct(), week.cumulativeReturnPct()))
                .containsExactly(new BigDecimal("2.0000"), new BigDecimal("10.2500"), new BigDecimal("-5.5000"),
                        new BigDecimal("-5.5000"));
    }

    @Test
    @DisplayName("AT-134 시가·고가·저가가 없는 날은 종가로 그리고, 휴장한 종목은 네 값 모두 앞 종가다")
    void candlesWithoutIntradayValues() {
        // A(시고저 없음) 100 → 110, B는 그날 휴장(앞 종가 50), 각 1주. 시 = (110 + 50) / 150, 고저도 같다.
        Result<String> result = ReturnSeries.calculate(
                List.of(position("A", "1", closes(MON, "100", MON.plusDays(1), "110"), always("1")),
                        position("B", "1", closes(MON, "50"), always("1"))),
                MON.plusDays(1), MON.plusDays(1), Interval.DAY);
        Point point = result.points().getFirst();
        assertThat(List.of(point.openPct(), point.highPct(), point.lowPct(), point.cumulativeReturnPct()))
                .containsOnly(new BigDecimal("6.6667"));

        // 잘못 온 고가(종가보다 낮음)는 시가·종가 밖으로 넓힌다: 고가 ≥ 시가·종가 ≥ 저가.
        NavigableMap<LocalDate, Bar> odd = new TreeMap<>();
        odd.put(MON, Bar.closeOnly(new BigDecimal("100")));
        odd.put(MON.plusDays(1), bar("100", "101", "104", "103"));
        Point widened = ReturnSeries.calculate(
                List.of(position("A", "1", odd, always("1"))), MON.plusDays(1), MON.plusDays(1), Interval.DAY)
                .points().getFirst();
        assertThat(widened.highPct()).isEqualByComparingTo("3");
        assertThat(widened.lowPct()).isEqualByComparingTo("0");
    }
}
