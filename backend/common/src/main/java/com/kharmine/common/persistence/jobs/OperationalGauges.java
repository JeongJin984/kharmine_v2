package com.kharmine.common.persistence.jobs;

import static com.kharmine.common.persistence.Sql.utc;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * DB 상태에서 읽는 지표 (ARCH 7장). worker만 만든다(프로세스마다 같은 값을 중복으로 내지 않게).
 * 한 번 읽은 값은 15초 동안 다시 쓴다.
 */
public class OperationalGauges implements MeterBinder {

    private static final Duration CACHE = Duration.ofSeconds(15);
    /** 가격 기준시각이 이보다 오래되면 "오래됨"이다(평가의 신선도 규칙과 같은 값을 생성자로 받는다). */
    private final Duration staleAfter;
    private final JdbcClient jdbc;
    private final Clock clock;
    private Values cached;
    private Instant readAt;

    private record Values(
            double priceLagSeconds, double stale, double missing, double queueOldestAgeSeconds, double reportsPending) {
    }

    public OperationalGauges(JdbcClient jdbc, Clock clock, Duration staleAfter) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.staleAfter = staleAfter;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Map.<String, ToDoubleFunction<Values>>of(
                        "price.lag.seconds", Values::priceLagSeconds,
                        "instruments.stale", Values::stale,
                        "price.missing", Values::missing,
                        "queue.oldest.age.seconds", Values::queueOldestAgeSeconds,
                        "report.object.pending", Values::reportsPending)
                .forEach((name, value) ->
                        Gauge.builder(name, this, gauges -> value.applyAsDouble(gauges.values())).register(registry));
    }

    private synchronized Values values() {
        Instant now = clock.instant();
        if (cached == null || readAt.plus(CACHE).isBefore(now)) {
            cached = read(now);
            readAt = now;
        }
        return cached;
    }

    private Values read(Instant now) {
        String held = """
                FROM (SELECT DISTINCT s.instrument_id AS id FROM asset_slot s
                      JOIN asset_account a ON a.id = s.account_id AND a.status = 'ACTIVE'
                      JOIN holding_current h ON h.asset_slot_id = s.id AND h.quantity <> 0
                      WHERE s.instrument_id IS NOT NULL) held
                LEFT JOIN price_current c ON c.instrument_id = held.id
                LEFT JOIN price_snapshot p ON p.id = c.price_snapshot_id
                """;
        return jdbc.sql("SELECT (SELECT MIN(p.as_of) " + held + ") AS oldest_price,"
                        + " (SELECT COUNT(*) " + held + " WHERE p.as_of < ?) AS stale,"
                        + " (SELECT COUNT(*) " + held + " WHERE p.id IS NULL) AS missing,"
                        + """
                         (SELECT MIN(t.created_at) FROM job_task t JOIN job_request r ON r.id = t.job_request_id
                          WHERE t.status = 'QUEUED' AND r.status IN ('QUEUED', 'RUNNING')) AS oldest_task,
                         (SELECT COUNT(*) FROM report_object WHERE status = 'PENDING') AS reports_pending
                        """)
                .param(utc(now.minus(staleAfter)))
                .query((rs, n) -> new Values(
                        age(rs.getObject("oldest_price", LocalDateTime.class), now), rs.getDouble("stale"),
                        rs.getDouble("missing"), age(rs.getObject("oldest_task", LocalDateTime.class), now),
                        rs.getDouble("reports_pending")))
                .single();
    }

    /** 대상이 없으면 0. */
    private static double age(LocalDateTime at, Instant now) {
        return at == null ? 0 : Math.max(0, Duration.between(at.toInstant(ZoneOffset.UTC), now).toSeconds());
    }
}
