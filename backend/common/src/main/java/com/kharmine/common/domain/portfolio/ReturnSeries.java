package com.kharmine.common.domain.portfolio;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * 수익률 그래프 계산 (SPEC 9장, ADR 0041). 포트폴리오를 하나의 ETF처럼 본다.
 *
 * <p>하루 수익률 = 앞 날 끝에 담겨 있던 종목·수량이 그날 종가로 얼마나 변했는지.
 * {@code Σ(수량 × 환율 × 그날 종가) / Σ(수량 × 환율 × 앞 종가) − 1}. 그날 시세가 없는 종목은 앞 종가를 그대로 쓴다.
 * 환율은 양쪽에 같은 값을 써서 환율 변동을 넣지 않는다. 현금·입출금·당일 매매는 들어가지 않는다.
 *
 * <p>캔들의 시가·고가·저가도 같은 식에 종목별 시가·고가·저가를 넣은 값이다. 종목마다 고저를 찍은 시각이 달라
 * 포트폴리오의 실제 장중 고저와 같지는 않다.
 */
public final class ReturnSeries {

    public enum Interval {
        DAY,
        WEEK,
        MONTH
    }

    /** 한 종목의 하루 시세. 시가·고가·저가는 없을 수 있다(그러면 종가로 본다). */
    public record Bar(BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {

        public static Bar closeOnly(BigDecimal close) {
            return new Bar(null, null, null, close);
        }
    }

    /**
     * 수익률은 % 단위다. {@code periodStart}는 그 기간의 첫 날(일별이면 date와 같다).
     * {@code openPct}·{@code highPct}·{@code lowPct}·{@code cumulativeReturnPct}(종가)는 조회 구간 첫 점의 앞 종가를 0으로 둔 누적 값이다.
     */
    public record Point(
            LocalDate periodStart, LocalDate date, BigDecimal returnPct, BigDecimal cumulativeReturnPct,
            BigDecimal openPct, BigDecimal highPct, BigDecimal lowPct) {
    }

    /**
     * 포트폴리오에 담긴 종목 하나(계좌별).
     *
     * @param key 빠진 종목을 셀 때 쓰는 식별자(종목 ID)
     * @param fxRate 상장 통화 1단위의 원화 값. 모르면 null
     * @param bars 거래일 → 시세. 조회 구간 앞의 값도 들어 있어야 첫 날의 "앞 종가"를 찾는다
     * @param quantityAtEndOf 그날 끝에 이 포트폴리오에 담겨 있던 수량(없으면 0)
     */
    public record Position<K>(
            K key, BigDecimal fxRate, NavigableMap<LocalDate, Bar> bars,
            Function<LocalDate, BigDecimal> quantityAtEndOf) {
    }

    public record Result<K>(List<Point> points, Set<K> excluded) {
    }

    /** 앞 종가 대비 그날의 시가·고가·저가·종가 비율. */
    private record Day(LocalDate date, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {
    }

    private static final MathContext MC = MathContext.DECIMAL64;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int PCT_SCALE = 4;

    private ReturnSeries() {
    }

    public static <K> Result<K> calculate(
            List<Position<K>> positions, LocalDate from, LocalDate to, Interval interval) {
        TreeSet<LocalDate> dates = new TreeSet<>();
        for (Position<K> position : positions) {
            dates.addAll(position.bars().subMap(from, true, to, true).keySet());
        }
        Set<K> excluded = new LinkedHashSet<>();
        List<Day> days = new ArrayList<>();
        for (LocalDate date : dates) {
            BigDecimal before = BigDecimal.ZERO;
            BigDecimal open = BigDecimal.ZERO;
            BigDecimal high = BigDecimal.ZERO;
            BigDecimal low = BigDecimal.ZERO;
            BigDecimal close = BigDecimal.ZERO;
            boolean tradedToday = false;
            for (Position<K> position : positions) {
                BigDecimal quantity = position.quantityAtEndOf().apply(date.minusDays(1));
                if (quantity == null || quantity.signum() <= 0) {
                    continue;
                }
                Map.Entry<LocalDate, Bar> previous = position.bars().lowerEntry(date);
                if (position.fxRate() == null || previous == null) {
                    // 값을 모르는 종목은 0원으로 치지 않고 뺀다.
                    excluded.add(position.key());
                    continue;
                }
                BigDecimal base = previous.getValue().close();
                Bar today = position.bars().get(date);
                tradedToday |= today != null;
                BigDecimal weight = quantity.multiply(position.fxRate(), MC);
                before = before.add(weight.multiply(base, MC), MC);
                // 그날 시세가 없으면 네 값 모두 앞 종가, 시가·고가·저가만 없으면 종가로 본다.
                BigDecimal c = today == null ? base : today.close();
                BigDecimal o = today == null ? base : today.open() == null ? c : today.open();
                BigDecimal h = today == null ? base : today.high() == null ? o.max(c) : today.high();
                BigDecimal l = today == null ? base : today.low() == null ? o.min(c) : today.low();
                close = close.add(weight.multiply(c, MC), MC);
                open = open.add(weight.multiply(o, MC), MC);
                high = high.add(weight.multiply(h.max(o).max(c), MC), MC);
                low = low.add(weight.multiply(l.min(o).min(c), MC), MC);
            }
            if (tradedToday && before.signum() > 0) {
                days.add(new Day(date, open.divide(before, MC), high.divide(before, MC), low.divide(before, MC),
                        close.divide(before, MC)));
            }
        }
        return new Result<>(group(days, interval), excluded);
    }

    private static List<Point> group(List<Day> days, Interval interval) {
        List<Point> points = new ArrayList<>();
        // 앞 날 종가까지의 누적(조회 구간 첫 점의 앞 종가 = 1).
        BigDecimal level = BigDecimal.ONE;
        BigDecimal period = BigDecimal.ONE;
        BigDecimal open = null;
        BigDecimal high = null;
        BigDecimal low = null;
        for (int i = 0; i < days.size(); i++) {
            Day day = days.get(i);
            BigDecimal dayOpen = level.multiply(day.open(), MC);
            BigDecimal dayHigh = level.multiply(day.high(), MC);
            BigDecimal dayLow = level.multiply(day.low(), MC);
            open = open == null ? dayOpen : open;
            high = high == null ? dayHigh : high.max(dayHigh);
            low = low == null ? dayLow : low.min(dayLow);
            period = period.multiply(day.close(), MC);
            level = level.multiply(day.close(), MC);
            boolean last = i + 1 == days.size()
                    || !startOf(days.get(i + 1).date(), interval).equals(startOf(day.date(), interval));
            if (last) {
                points.add(new Point(
                        startOf(day.date(), interval), day.date(), pct(period), pct(level), pct(open), pct(high),
                        pct(low)));
                period = BigDecimal.ONE;
                open = null;
                high = null;
                low = null;
            }
        }
        return points;
    }

    /** 주는 월요일부터, 월은 1일부터. */
    public static LocalDate startOf(LocalDate date, Interval interval) {
        return switch (interval) {
            case DAY -> date;
            case WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case MONTH -> date.withDayOfMonth(1);
        };
    }

    private static BigDecimal pct(BigDecimal factor) {
        return factor.subtract(BigDecimal.ONE).multiply(HUNDRED).setScale(PCT_SCALE, RoundingMode.HALF_UP);
    }
}
