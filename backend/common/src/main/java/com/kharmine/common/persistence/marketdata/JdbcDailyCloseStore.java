package com.kharmine.common.persistence.marketdata;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.utc;

import com.kharmine.common.application.marketdata.DailyCloseStore;
import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.marketdata.DailyClose;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import com.kharmine.common.domain.portfolio.ReturnSeries.Bar;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link DailyCloseStore}의 명시적 SQL 구현. */
@Repository
class JdbcDailyCloseStore implements DailyCloseStore {

    private final JdbcClient jdbc;

    JdbcDailyCloseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<LocalDate> lastTradeDate(UUID instrumentId) {
        return jdbc.sql("SELECT trade_date FROM daily_close WHERE instrument_id = ? ORDER BY trade_date DESC LIMIT 1")
                .param(bytes(instrumentId))
                .query((rs, rowNum) -> rs.getObject(1, LocalDate.class))
                .optional();
    }

    @Override
    public void upsert(UUID instrumentId, DailyClose close, ProviderRef provider, Instant fetchedAt) {
        jdbc.sql("""
                        INSERT INTO daily_close (instrument_id, trade_date, open_price, high_price, low_price,
                            close_price, currency, provider_id, price_source, fetched_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE open_price = VALUES(open_price), high_price = VALUES(high_price),
                            low_price = VALUES(low_price), close_price = VALUES(close_price),
                            currency = VALUES(currency),
                            provider_id = VALUES(provider_id), price_source = VALUES(price_source),
                            fetched_at = VALUES(fetched_at)
                        """)
                .params(bytes(instrumentId), close.tradeDate(), scaled(close.open()), scaled(close.high()),
                        scaled(close.low()), DecimalPolicy.toAmountScale(close.close()),
                        close.currency().getCurrencyCode(), bytes(provider.id()), provider.mode().name(),
                        utc(fetchedAt))
                .update();
    }

    @Override
    public Closes closes(Collection<UUID> instrumentIds, LocalDate from, LocalDate to) {
        Map<UUID, NavigableMap<LocalDate, Bar>> result = new HashMap<>();
        Set<String> sources = new TreeSet<>();
        if (instrumentIds.isEmpty()) {
            return new Closes(result, sources);
        }
        jdbc.sql("""
                        SELECT instrument_id, trade_date, open_price, high_price, low_price, close_price, price_source
                        FROM daily_close
                        WHERE instrument_id IN (:ids) AND trade_date BETWEEN :from AND :to
                        """)
                .param("ids", bytes(instrumentIds))
                .param("from", from)
                .param("to", to)
                .query(rs -> {
                    result.computeIfAbsent(UuidV7.fromBytes(rs.getBytes(1)), key -> new TreeMap<>())
                            .put(rs.getObject(2, LocalDate.class), new Bar(
                                    rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5),
                                    rs.getBigDecimal(6)));
                    sources.add(rs.getString(7));
                });
        return new Closes(result, sources);
    }

    private static BigDecimal scaled(BigDecimal value) {
        return value == null ? null : DecimalPolicy.toAmountScale(value);
    }
}
