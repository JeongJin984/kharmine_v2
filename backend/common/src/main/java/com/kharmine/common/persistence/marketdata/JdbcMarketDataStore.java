package com.kharmine.common.persistence.marketdata;

import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link MarketDataStore}의 MySQL 구현. 제공자 응답 원문은 저장하지 않는다. */
@Repository
class JdbcMarketDataStore implements MarketDataStore {

    private final JdbcClient jdbc;
    private final Ids ids;

    JdbcMarketDataStore(JdbcClient jdbc, Ids ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    @Override
    public ProviderRef activeProvider() {
        return jdbc.sql("SELECT id, code, mode FROM market_data_provider WHERE active = TRUE ORDER BY code LIMIT 1")
                .query((rs, rowNum) -> new ProviderRef(
                        UuidV7.fromBytes(rs.getBytes("id")), rs.getString("code"),
                        MarketDataMode.valueOf(rs.getString("mode"))))
                .single();
    }

    @Override
    @Transactional
    public boolean activateProvider(UUID newId, MarketDataCapabilities capabilities) {
        // 지금 활성 행을 잠가 두 worker가 동시에 떠도 차례로 처리한다.
        List<String> active = jdbc.sql("SELECT code FROM market_data_provider WHERE active = TRUE ORDER BY code FOR UPDATE")
                .query(String.class)
                .list();
        String markets = String.join(",", new TreeSet<>(capabilities.supportedMarkets()));
        jdbc.sql("""
                        INSERT INTO market_data_provider (id, code, mode, capabilities, active)
                        VALUES (:id, :code, :mode, JSON_OBJECT(
                            'supportedMarkets', CAST(CONCAT('["', REPLACE(:markets, ',', '","'), '"]') AS JSON),
                            'supportsFx', CAST(IF(:fx, 'true', 'false') AS JSON), 'requestsPerSecond', :rps), TRUE) AS new
                        ON DUPLICATE KEY UPDATE capabilities = new.capabilities, active = TRUE
                        """)
                .param("id", UuidV7.toBytes(newId))
                .param("code", capabilities.providerCode())
                .param("mode", capabilities.mode().name())
                .param("markets", markets)
                .param("fx", capabilities.supportsFx())
                .param("rps", capabilities.rateLimitPolicy().requestsPerSecond())
                .update();
        if (active.equals(List.of(capabilities.providerCode()))) {
            return false;
        }
        jdbc.sql("UPDATE market_data_provider SET active = FALSE WHERE code <> ?")
                .param(capabilities.providerCode())
                .update();
        // 이전 제공자의 가격을 최신 값으로 남기지 않는다. 다시 받을 때까지 "가격 없음"이다.
        jdbc.sql("""
                        UPDATE price_current c LEFT JOIN price_snapshot s ON s.id = c.price_snapshot_id
                        SET c.price_snapshot_id = NULL, c.generation = c.generation + 1, c.last_fetched_at = NULL,
                            c.last_success_at = NULL, c.last_failure_at = NULL
                        WHERE s.id IS NULL
                           OR s.provider_id <> (SELECT id FROM market_data_provider WHERE active = TRUE)
                        """)
                .update();
        jdbc.sql("""
                        UPDATE fx_current c LEFT JOIN fx_snapshot s ON s.id = c.fx_snapshot_id
                        SET c.fx_snapshot_id = NULL, c.generation = c.generation + 1, c.last_fetched_at = NULL,
                            c.last_success_at = NULL, c.last_failure_at = NULL
                        WHERE s.id IS NULL
                           OR s.provider_id <> (SELECT id FROM market_data_provider WHERE active = TRUE)
                        """)
                .update();
        return true;
    }

    @Override
    public boolean activeProviderHasInstruments() {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM provider_instrument_map m
                                       JOIN market_data_provider p ON p.id = m.provider_id AND p.active = TRUE)
                        """)
                .query(Boolean.class)
                .single();
    }

    @Override
    public Settings settings() {
        return jdbc.sql("""
                        SELECT price_cache_ttl_seconds, refresh_button_cooldown_seconds
                        FROM market_data_setting WHERE singleton_key = 'GLOBAL'
                        """)
                .query((rs, rowNum) -> new Settings(rs.getInt(1), rs.getInt(2)))
                .single();
    }

    @Override
    public List<InstrumentTarget> targets(Collection<UUID> instrumentIds) {
        // 종목마다 한 줄만 돌려준다. 유효한 매핑이 둘 이상이어도 같은 종목을 두 번 받지 않는다.
        if (instrumentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT i.id, MIN(m.provider_instrument_id) AS provider_instrument_id, i.venue_mic, i.symbol,
                               i.currency
                        FROM instrument i
                        LEFT JOIN provider_instrument_map m ON m.instrument_id = i.id AND m.valid_to IS NULL
                            AND m.provider_id = (SELECT id FROM market_data_provider WHERE active = TRUE
                                                 ORDER BY code LIMIT 1)
                        WHERE i.id IN (:ids)
                        GROUP BY i.id, i.venue_mic, i.symbol, i.currency
                        ORDER BY i.venue_mic, i.symbol
                        """)
                .param("ids", byteList(instrumentIds))
                .query((rs, rowNum) -> new InstrumentTarget(
                        UuidV7.fromBytes(rs.getBytes("id")), rs.getString("provider_instrument_id"),
                        rs.getString("venue_mic"), rs.getString("symbol"), rs.getString("currency")))
                .list();
    }

    private static final String HELD_FROM = """
             FROM asset_slot s
             JOIN asset_account a ON a.id = s.account_id AND a.status = 'ACTIVE'
             JOIN holding_current h ON h.asset_slot_id = s.id AND h.quantity <> 0
             LEFT JOIN instrument i ON i.id = s.instrument_id
            """;

    @Override
    public Set<UUID> heldInstrumentIds(UUID ownerUserId, UUID accountId) {
        return new HashSet<>(heldQuery(
                        "SELECT DISTINCT s.instrument_id" + HELD_FROM + " WHERE s.kind = 'SECURITY'", ownerUserId,
                        accountId)
                .query((rs, rowNum) -> UuidV7.fromBytes(rs.getBytes(1)))
                .list());
    }

    @Override
    public Set<String> heldForeignCurrencies(UUID ownerUserId, UUID accountId) {
        return new HashSet<>(heldQuery(
                        "SELECT DISTINCT COALESCE(i.currency, s.cash_currency)" + HELD_FROM
                                + " WHERE COALESCE(i.currency, s.cash_currency) <> 'KRW'",
                        ownerUserId, accountId)
                .query(String.class)
                .list());
    }

    @Override
    public Set<UUID> allHeldInstrumentIds() {
        Set<UUID> ids = new java.util.LinkedHashSet<>(heldInstrumentIds(null, null));
        // 현재 계획의 목표에만 있는 종목도 받는다(목표만 있는 항목 표시). 사용자 정보는 결과에 없다.
        jdbc.sql("""
                        SELECT DISTINCT t.instrument_id
                        FROM portfolio p JOIN portfolio_target t ON t.plan_version_id = p.current_plan_version_id
                        WHERE p.status <> 'ARCHIVED' AND t.instrument_id IS NOT NULL
                        """)
                .query(byte[].class)
                .list()
                .forEach(row -> ids.add(UuidV7.fromBytes(row)));
        return ids;
    }

    @Override
    public Set<String> allHeldForeignCurrencies() {
        return heldForeignCurrencies(null, null);
    }

    private JdbcClient.StatementSpec heldQuery(String sql, UUID ownerUserId, UUID accountId) {
        List<Object> params = new ArrayList<>();
        StringBuilder full = new StringBuilder(sql);
        if (ownerUserId != null) {
            full.append(" AND s.owner_user_id = ?");
            params.add(UuidV7.toBytes(ownerUserId));
        }
        if (accountId != null) {
            full.append(" AND s.account_id = ?");
            params.add(UuidV7.toBytes(accountId));
        }
        return jdbc.sql(full.toString()).params(params);
    }

    @Override
    public Map<UUID, Instant> priceLastFetchedAt(Collection<UUID> instrumentIds) {
        Map<UUID, Instant> result = new HashMap<>();
        if (instrumentIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT instrument_id, last_fetched_at FROM price_current
                        WHERE instrument_id IN (:ids) AND last_fetched_at IS NOT NULL
                        """)
                .param("ids", byteList(instrumentIds))
                .query(rs -> {
                    result.put(UuidV7.fromBytes(rs.getBytes(1)), instant(rs, 2));
                });
        return result;
    }

    @Override
    public Map<String, Instant> fxLastFetchedAt(Collection<String> currencies) {
        Map<String, Instant> result = new HashMap<>();
        if (currencies.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT quote_currency, last_fetched_at FROM fx_current
                        WHERE quote_currency IN (:codes) AND last_fetched_at IS NOT NULL
                        """)
                .param("codes", new ArrayList<>(currencies))
                .query(rs -> {
                    result.put(rs.getString(1), instant(rs, 2));
                });
        return result;
    }

    @Override
    public boolean beginFetch(UUID instrumentId, UUID jobRequestId, Instant now, Instant expiresAt) {
        // 넣기를 먼저 시도하고, 이미 있으면 만료된 것만 넘겨받는다(없는 행을 먼저 지우면 동시 요청끼리 교착이 난다).
        int inserted = jdbc.sql("""
                        INSERT IGNORE INTO price_fetch_inflight (instrument_id, job_request_id, started_at, expires_at)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(UuidV7.toBytes(instrumentId), UuidV7.toBytes(jobRequestId), utc(now), utc(expiresAt))
                .update();
        if (inserted == 1) {
            return true;
        }
        return jdbc.sql("""
                        UPDATE price_fetch_inflight SET job_request_id = ?, started_at = ?, expires_at = ?
                        WHERE instrument_id = ? AND expires_at <= ?
                        """)
                .params(UuidV7.toBytes(jobRequestId), utc(now), utc(expiresAt), UuidV7.toBytes(instrumentId), utc(now))
                .update() == 1;
    }

    @Override
    public void endFetch(UUID instrumentId, UUID jobRequestId) {
        jdbc.sql("DELETE FROM price_fetch_inflight WHERE instrument_id = ? AND job_request_id = ?")
                .params(UuidV7.toBytes(instrumentId), UuidV7.toBytes(jobRequestId))
                .update();
    }

    @Override
    @Transactional
    public boolean applyPrice(UUID snapshotId, PriceResult.Item item, ProviderRef provider, Instant fetchedAt) {
        byte[] instrument = UuidV7.toBytes(item.instrumentId());
        byte[] snapshot = UuidV7.toBytes(snapshotId);
        jdbc.sql("""
                        INSERT INTO price_snapshot (id, instrument_id, price, currency, price_type, as_of, provider_id,
                            price_source, fetched_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(snapshot, instrument, DecimalPolicy.toAmountScale(item.price()),
                        item.currency().getCurrencyCode(), item.priceType().name(), utc(item.asOf()),
                        UuidV7.toBytes(provider.id()), provider.mode().name(), utc(fetchedAt))
                .update();
        jdbc.sql("INSERT IGNORE INTO price_current (instrument_id, price_snapshot_id, generation) VALUES (?, NULL, 0)")
                .param(instrument)
                .update();
        // 기준시각이 더 새로울 때만 포인터를 옮긴다. 오래된 작업의 결과는 스냅샷으로만 남는다.
        jdbc.sql("""
                        UPDATE price_current c LEFT JOIN price_snapshot s ON s.id = c.price_snapshot_id
                        SET c.generation = c.generation + IF(s.id IS NULL OR s.as_of < ?, 1, 0),
                            c.price_snapshot_id = IF(s.id IS NULL OR s.as_of < ?, ?, c.price_snapshot_id),
                            c.last_fetched_at = GREATEST(COALESCE(c.last_fetched_at, ?), ?),
                            c.last_success_at = GREATEST(COALESCE(c.last_success_at, ?), ?)
                        WHERE c.instrument_id = ?
                        """)
                .params(utc(item.asOf()), utc(item.asOf()), snapshot, utc(fetchedAt), utc(fetchedAt), utc(fetchedAt),
                        utc(fetchedAt), instrument)
                .update();
        return jdbc.sql("SELECT price_snapshot_id = ? FROM price_current WHERE instrument_id = ?")
                .params(snapshot, instrument)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void markPriceFailure(UUID instrumentId, Instant now) {
        jdbc.sql("""
                        INSERT INTO price_current (instrument_id, price_snapshot_id, generation, last_failure_at)
                        VALUES (?, NULL, 0, ?) AS new
                        ON DUPLICATE KEY UPDATE last_failure_at = new.last_failure_at
                        """)
                .params(UuidV7.toBytes(instrumentId), utc(now))
                .update();
    }

    @Override
    @Transactional
    public boolean applyFx(UUID snapshotId, FxResult.Item item, ProviderRef provider, Instant fetchedAt) {
        String currency = item.quoteCurrency().getCurrencyCode();
        byte[] snapshot = UuidV7.toBytes(snapshotId);
        jdbc.sql("""
                        INSERT INTO fx_snapshot (id, quote_currency, base_currency, rate, as_of, provider_id,
                            price_source, fetched_at)
                        VALUES (?, ?, 'KRW', ?, ?, ?, ?, ?)
                        """)
                .params(snapshot, currency, DecimalPolicy.toFxRateScale(item.rate()), utc(item.asOf()),
                        UuidV7.toBytes(provider.id()), provider.mode().name(), utc(fetchedAt))
                .update();
        jdbc.sql("INSERT IGNORE INTO fx_current (quote_currency, fx_snapshot_id, generation) VALUES (?, NULL, 0)")
                .param(currency)
                .update();
        jdbc.sql("""
                        UPDATE fx_current c LEFT JOIN fx_snapshot s ON s.id = c.fx_snapshot_id
                        SET c.generation = c.generation + IF(s.id IS NULL OR s.as_of < ?, 1, 0),
                            c.fx_snapshot_id = IF(s.id IS NULL OR s.as_of < ?, ?, c.fx_snapshot_id),
                            c.last_fetched_at = GREATEST(COALESCE(c.last_fetched_at, ?), ?),
                            c.last_success_at = GREATEST(COALESCE(c.last_success_at, ?), ?)
                        WHERE c.quote_currency = ?
                        """)
                .params(utc(item.asOf()), utc(item.asOf()), snapshot, utc(fetchedAt), utc(fetchedAt), utc(fetchedAt),
                        utc(fetchedAt), currency)
                .update();
        return jdbc.sql("SELECT fx_snapshot_id = ? FROM fx_current WHERE quote_currency = ?")
                .params(snapshot, currency)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void markFxFailure(String currency, Instant now) {
        jdbc.sql("""
                        INSERT INTO fx_current (quote_currency, fx_snapshot_id, generation, last_failure_at)
                        VALUES (?, NULL, 0, ?) AS new
                        ON DUPLICATE KEY UPDATE last_failure_at = new.last_failure_at
                        """)
                .params(currency, utc(now))
                .update();
    }

    @Override
    public Map<UUID, Quote> priceQuotes(Collection<UUID> instrumentIds) {
        Map<UUID, Quote> result = new HashMap<>();
        if (instrumentIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT c.instrument_id, s.price, s.as_of, s.price_source, c.last_success_at, c.last_failure_at
                        FROM price_current c JOIN price_snapshot s ON s.id = c.price_snapshot_id
                        WHERE c.instrument_id IN (:ids)
                        """)
                .param("ids", byteList(instrumentIds))
                .query(rs -> {
                    result.put(UuidV7.fromBytes(rs.getBytes(1)), quote(rs));
                });
        return result;
    }

    @Override
    public Map<String, Quote> fxQuotes(Collection<String> currencies) {
        Map<String, Quote> result = new HashMap<>();
        if (currencies.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT c.quote_currency, s.rate, s.as_of, s.price_source, c.last_success_at, c.last_failure_at
                        FROM fx_current c JOIN fx_snapshot s ON s.id = c.fx_snapshot_id
                        WHERE c.quote_currency IN (:codes)
                        """)
                .param("codes", new ArrayList<>(currencies))
                .query(rs -> {
                    result.put(rs.getString(1), quote(rs));
                });
        return result;
    }

    @Override
    public Optional<Instant> oldestLiveFxAsOf(Collection<String> currencies) {
        if (currencies.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                        SELECT s.as_of
                        FROM fx_current c JOIN fx_snapshot s ON s.id = c.fx_snapshot_id
                        WHERE c.quote_currency IN (:codes) AND s.price_source = 'LIVE'
                        ORDER BY s.as_of LIMIT 1
                        """)
                .param("codes", new ArrayList<>(currencies))
                .query((rs, rowNum) -> nullableInstant(rs, 1))
                .optional();
    }

    @Override
    public MarketStatus status(Instant now) {
        MarketDataMode mode = activeProvider().mode();
        LocalDateTime staleBefore = utc(now.minus(AssetValuation.FRESH_WINDOW));
        return jdbc.sql("""
                        SELECT MAX(c.last_success_at), MAX(c.last_failure_at), COUNT(*),
                               COALESCE(SUM(s.id IS NULL OR s.as_of < ?
                                   OR (c.last_failure_at IS NOT NULL
                                       AND (c.last_success_at IS NULL OR c.last_failure_at > c.last_success_at))), 0)
                        FROM price_current c LEFT JOIN price_snapshot s ON s.id = c.price_snapshot_id
                        """)
                .param(staleBefore)
                .query((rs, rowNum) -> new MarketStatus(
                        mode, nullableInstant(rs, 1), nullableInstant(rs, 2), rs.getInt(3), rs.getInt(4)))
                .single();
    }

    @Override
    @Transactional
    public boolean upsertInstrument(InstrumentMasterPage.Item item, ProviderRef provider, Instant now, LocalDate today) {
        Optional<byte[]> existing = jdbc.sql("SELECT id FROM instrument WHERE active_listing_key = ?")
                .param(item.mic() + ":" + item.symbol())
                .query(byte[].class)
                .optional();
        byte[] instrumentId;
        boolean created = existing.isEmpty();
        if (created) {
            instrumentId = UuidV7.toBytes(ids.next());
            jdbc.sql("""
                            INSERT INTO instrument (id, created_at, updated_at, venue_mic, symbol, currency, asset_type,
                                name, isin, fractional_allowed, valid_from)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(instrumentId, utc(now), utc(now), item.mic(), item.symbol(),
                            item.currency().getCurrencyCode(), item.assetType(), item.name(), item.isin(),
                            "ETF".equals(item.assetType()), today)
                    .update();
        } else {
            instrumentId = existing.get();
            jdbc.sql("UPDATE instrument SET name = ?, isin = COALESCE(?, isin), updated_at = ? WHERE id = ?")
                    .params(item.name(), item.isin(), utc(now), instrumentId)
                    .update();
        }
        // 이미 다른 종목에 연결된 제공자 코드는 건드리지 않는다(자동으로 바꿔 끼우지 않는다).
        boolean alreadyMapped = jdbc.sql("""
                        SELECT COUNT(*) FROM provider_instrument_map
                        WHERE provider_id = ? AND provider_instrument_id = ? AND valid_to IS NULL
                        """)
                .params(UuidV7.toBytes(provider.id()), item.providerInstrumentId())
                .query(Integer.class)
                .single() > 0;
        if (!alreadyMapped) {
            jdbc.sql("""
                            INSERT IGNORE INTO provider_instrument_map (provider_id, provider_instrument_id,
                                instrument_id, valid_from, valid_to)
                            VALUES (?, ?, ?, ?, NULL)
                            """)
                    .params(UuidV7.toBytes(provider.id()), item.providerInstrumentId(), instrumentId, today)
                    .update();
        }
        return created;
    }

    @Override
    public void quarantineUnmapped(UUID providerId, UUID instrumentId, Instant now) {
        // 이미 지원 안 함으로 처리한 종목은 다시 열지 않는다.
        jdbc.sql("""
                        INSERT IGNORE INTO instrument_mapping_issue (id, created_at, updated_at, version, provider_id,
                            issue_type, instrument_id, provider_instrument_id, candidates, status)
                        SELECT ?, ?, ?, 0, ?, 'UNMAPPED_INSTRUMENT', ?, NULL, NULL, 'OPEN'
                        FROM DUAL
                        WHERE NOT EXISTS (SELECT 1 FROM instrument_mapping_issue x
                                          WHERE x.provider_id = ? AND x.instrument_id = ? AND x.status = 'UNSUPPORTED')
                        """)
                .params(UuidV7.toBytes(ids.next()), utc(now), utc(now), UuidV7.toBytes(providerId),
                        UuidV7.toBytes(instrumentId), UuidV7.toBytes(providerId), UuidV7.toBytes(instrumentId))
                .update();
    }

    private static Quote quote(ResultSet rs) throws SQLException {
        return new Quote(
                rs.getBigDecimal(2), instant(rs, 3), PriceSource.valueOf(rs.getString(4)), nullableInstant(rs, 5),
                nullableInstant(rs, 6));
    }

    private static List<byte[]> byteList(Collection<UUID> ids) {
        return ids.stream().map(UuidV7::toBytes).toList();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private static Instant nullableInstant(ResultSet rs, int column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
