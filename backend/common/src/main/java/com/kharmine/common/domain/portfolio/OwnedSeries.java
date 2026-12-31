package com.kharmine.common.domain.portfolio;

import com.kharmine.common.domain.portfolio.ReturnSeries.Bar;
import com.kharmine.common.domain.portfolio.ReturnSeries.Interval;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * 매입가 기준 수익률과 수익금 (SPEC 9장, ADR 0041). 포트폴리오를 "ETF를 샀다"는 관점으로 본다.
 *
 * <p>그날 종가로 본 평가 손익 {@code Σ 수량 × 환율 × (종가 − 평균 매입 단가)}을 매입액으로 나눈 것이 수익률이다.
 * 비싸게 더 사면 내려간다. 수익금은 평가 손익에 그날까지의 확정 손익을 더한 값이다. 환율은 지금 값을 쓴다.
 */
public final class OwnedSeries {

    /**
     * 그날 끝의 보유 상태.
     *
     * @param averageCost 평균 매입 단가(상장 통화). 모르면 null
     * @param realized 그날까지의 확정 손익 누적(상장 통화)
     */
    public record Holding(BigDecimal quantity, BigDecimal averageCost, BigDecimal realized) {

        public static final Holding NONE = new Holding(BigDecimal.ZERO, null, BigDecimal.ZERO);
    }

    public record Position<K>(
            K key, BigDecimal fxRate, NavigableMap<LocalDate, Bar> bars, Function<LocalDate, Holding> atEndOf) {
    }

    /**
     * {@code returnPct}는 매입가 대비 %, {@code profit}은 평가 손익 + 확정 손익이다. {@code returnChangePp}와
     * {@code profitChange}는 앞 점(앞 기간의 마지막 날) 대비 변화다.
     */
    public record Point(
            LocalDate periodStart, LocalDate date, BigDecimal returnPct, BigDecimal returnChangePp, BigDecimal profit,
            BigDecimal profitChange, BigDecimal unrealized, BigDecimal realized) {
    }

    public record Result<K>(List<Point> points, Set<K> excluded) {
    }

    private record Day(LocalDate date, BigDecimal returnPct, BigDecimal unrealized, BigDecimal realized) {

        BigDecimal profit() {
            return unrealized.add(realized);
        }
    }

    private static final MathContext MC = MathContext.DECIMAL64;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int SCALE = 4;

    private OwnedSeries() {
    }

    /**
     * @param from 이 날짜부터의 점을 돌려준다. 그 앞의 시세가 {@code bars}에 있으면 첫 점의 변화를 계산하는 데 쓴다
     */
    public static <K> Result<K> calculate(
            List<Position<K>> positions, LocalDate from, LocalDate to, Interval interval) {
        TreeSet<LocalDate> dates = new TreeSet<>();
        for (Position<K> position : positions) {
            dates.addAll(position.bars().headMap(to, true).keySet());
        }
        Set<K> excluded = new LinkedHashSet<>();
        List<Day> days = new ArrayList<>();
        for (LocalDate date : dates) {
            BigDecimal cost = BigDecimal.ZERO;
            BigDecimal value = BigDecimal.ZERO;
            BigDecimal realized = BigDecimal.ZERO;
            for (Position<K> position : positions) {
                Holding holding = position.atEndOf().apply(date);
                if (position.fxRate() != null) {
                    realized = realized.add(holding.realized().multiply(position.fxRate(), MC), MC);
                }
                if (holding.quantity().signum() <= 0) {
                    continue;
                }
                Map.Entry<LocalDate, Bar> close = position.bars().floorEntry(date);
                if (position.fxRate() == null || close == null || holding.averageCost() == null) {
                    // 값을 모르는 보유분은 0원으로 치지 않고 뺀다.
                    if (!date.isBefore(from)) {
                        excluded.add(position.key());
                    }
                    continue;
                }
                BigDecimal weight = holding.quantity().multiply(position.fxRate(), MC);
                cost = cost.add(weight.multiply(holding.averageCost(), MC), MC);
                value = value.add(weight.multiply(close.getValue().close(), MC), MC);
            }
            if (cost.signum() > 0 || realized.signum() != 0) {
                BigDecimal unrealized = value.subtract(cost, MC);
                // 다 팔아 매입액이 없는 날은 수익률이 0이다(확정 손익은 수익금에 남는다).
                BigDecimal returnPct = cost.signum() > 0 ? unrealized.multiply(HUNDRED).divide(cost, MC) : BigDecimal.ZERO;
                days.add(new Day(date, returnPct, unrealized, realized));
            }
        }
        return new Result<>(group(days, from, interval), excluded);
    }

    private static List<Point> group(List<Day> days, LocalDate from, Interval interval) {
        List<Point> points = new ArrayList<>();
        Day previous = null;
        for (int i = 0; i < days.size(); i++) {
            Day day = days.get(i);
            boolean last = i + 1 == days.size() || !ReturnSeries.startOf(days.get(i + 1).date(), interval)
                    .equals(ReturnSeries.startOf(day.date(), interval));
            if (!last) {
                continue;
            }
            if (!day.date().isBefore(from)) {
                points.add(new Point(
                        ReturnSeries.startOf(day.date(), interval), day.date(), scaled(day.returnPct()),
                        scaled(previous == null ? day.returnPct() : day.returnPct().subtract(previous.returnPct())),
                        scaled(day.profit()),
                        scaled(previous == null ? day.profit() : day.profit().subtract(previous.profit())),
                        scaled(day.unrealized()), scaled(day.realized())));
            }
            previous = day;
        }
        return points;
    }

    private static BigDecimal scaled(BigDecimal value) {
        return value.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
