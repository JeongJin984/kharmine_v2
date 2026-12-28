package com.kharmine.common.persistence.portfolio;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.portfolio.SnapshotStore;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PortfolioValuation.DriftState;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Item;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** {@link SnapshotStore}의 명시적 SQL 구현. */
@Repository
class JdbcSnapshotStore implements SnapshotStore {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String HOLDING_SELECT = """
            SELECT a.id AS allocation_id, s.id AS slot_id, s.account_id, ac.ledger_generation, s.kind,
                   s.instrument_id, COALESCE(i.currency, s.cash_currency) AS currency, h.quantity,
                   a.quantity AS allocated_quantity, a.average_cost AS allocated_cost
            FROM portfolio_allocation a
            JOIN asset_slot s ON s.id = a.asset_slot_id
            JOIN asset_account ac ON ac.id = s.account_id
            LEFT JOIN holding_current h ON h.asset_slot_id = s.id
            LEFT JOIN instrument i ON i.id = s.instrument_id
            """;

    private static final String SNAPSHOT_SELECT = """
            SELECT s.id, s.portfolio_id, s.valuation_at, s.created_at, s.plan_version_id, v.version_no, s.input_hash,
                   s.generation, s.total_value_krw, s.known_value_krw, s.calculation_status, s.freshness,
                   s.price_source, s.price_as_of_min, s.price_as_of_max,
                   CAST(s.unknown_asset_slot_ids AS CHAR) AS unknown_ids,
                   CAST(s.excluded_asset_slot_ids AS CHAR) AS excluded_ids, s.redaction_reason, s.redacted_at
            FROM portfolio_snapshot s LEFT JOIN portfolio_plan_version v ON v.id = s.plan_version_id
            """;

    private final JdbcClient jdbc;

    JdbcSnapshotStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AllocatedHolding> currentHoldings(UUID portfolioId) {
        return jdbc.sql(HOLDING_SELECT + " WHERE a.portfolio_id = ? AND a.valid_to IS NULL ORDER BY a.id")
                .param(bytes(portfolioId))
                .query(JdbcSnapshotStore::holding)
                .list();
    }

    @Override
    public List<AllocatedHolding> slotsAllocatedAt(UUID portfolioId, Instant at) {
        return jdbc.sql(HOLDING_SELECT + """
                         WHERE a.portfolio_id = ? AND a.valid_from <= ? AND (a.valid_to IS NULL OR a.valid_to > ?)
                        ORDER BY a.id
                        """)
                .params(bytes(portfolioId), utc(at), utc(at))
                .query((rs, rowNum) -> holding(rs, rowNum).withQuantity(null))
                .list();
    }

    @Override
    public Map<UUID, QuoteRef> currentPrices(Collection<UUID> instrumentIds) {
        Map<UUID, QuoteRef> result = new HashMap<>();
        if (instrumentIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT c.instrument_id, s.id, c.generation, s.price, s.as_of, s.price_source,
                               c.last_success_at, c.last_failure_at
                        FROM price_current c JOIN price_snapshot s ON s.id = c.price_snapshot_id
                        WHERE c.instrument_id IN (:ids)
                        """)
                .param("ids", bytes(instrumentIds))
                .query(rs -> {
                    result.put(UuidV7.fromBytes(rs.getBytes(1)), quoteRef(rs, true));
                });
        return result;
    }

    @Override
    public Map<String, QuoteRef> currentFxRates(Collection<String> currencies) {
        Map<String, QuoteRef> result = new HashMap<>();
        if (currencies.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT c.quote_currency, s.id, c.generation, s.rate, s.as_of, s.price_source,
                               c.last_success_at, c.last_failure_at
                        FROM fx_current c JOIN fx_snapshot s ON s.id = c.fx_snapshot_id
                        WHERE c.quote_currency IN (:codes)
                        """)
                .param("codes", new ArrayList<>(currencies))
                .query(rs -> {
                    result.put(rs.getString(1), quoteRef(rs, true));
                });
        return result;
    }

    @Override
    public Map<UUID, QuoteRef> pricesAt(Collection<UUID> instrumentIds, Instant at) {
        Map<UUID, QuoteRef> result = new HashMap<>();
        for (UUID instrumentId : instrumentIds) {
            // 기준시각도, 우리가 받은 시각도 그 시점 이전이어야 한다(그때 알 수 없던 값을 쓰지 않는다).
            jdbc.sql("""
                            SELECT instrument_id, id, 0 AS generation, price, as_of, price_source
                            FROM price_snapshot
                            WHERE instrument_id = ? AND as_of <= ? AND fetched_at <= ?
                            ORDER BY as_of DESC, id DESC LIMIT 1
                            """)
                    .params(bytes(instrumentId), utc(at), utc(at))
                    .query(rs -> {
                        result.put(instrumentId, quoteRef(rs, false));
                    });
        }
        return result;
    }

    @Override
    public Map<String, QuoteRef> fxRatesAt(Collection<String> currencies, Instant at) {
        Map<String, QuoteRef> result = new HashMap<>();
        for (String currency : currencies) {
            jdbc.sql("""
                            SELECT quote_currency, id, 0 AS generation, rate, as_of, price_source
                            FROM fx_snapshot
                            WHERE quote_currency = ? AND as_of <= ? AND fetched_at <= ?
                            ORDER BY as_of DESC, id DESC LIMIT 1
                            """)
                    .params(currency, utc(at), utc(at))
                    .query(rs -> {
                        result.put(currency, quoteRef(rs, false));
                    });
        }
        return result;
    }

    @Override
    public Set<UUID> unsupportedInstruments(Collection<UUID> instrumentIds) {
        if (instrumentIds.isEmpty()) {
            return Set.of();
        }
        return jdbc.sql("""
                        SELECT DISTINCT m.instrument_id
                        FROM instrument_mapping_issue m JOIN market_data_provider p ON p.id = m.provider_id
                        WHERE p.active = TRUE AND m.status = 'UNSUPPORTED' AND m.instrument_id IN (:ids)
                        """)
                .param("ids", bytes(instrumentIds))
                .query(byte[].class)
                .list()
                .stream()
                .map(UuidV7::fromBytes)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Override
    public UUID saveSnapshot(NewSnapshot snapshot, Instant now) {
        Optional<UUID> existing = findByInputs(snapshot);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            jdbc.sql("""
                            INSERT INTO portfolio_snapshot (id, created_at, portfolio_id, valuation_at,
                                plan_version_id, input_hash, calculation_version, generation, total_value_krw,
                                known_value_krw, calculation_status, freshness, price_source, price_as_of_min,
                                price_as_of_max, unknown_asset_slot_ids, excluded_asset_slot_ids)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(bytes(snapshot.id()), utc(now), bytes(snapshot.portfolioId()),
                            utc(snapshot.valuationAt()), bytes(snapshot.planVersionId()), snapshot.inputHash(),
                            snapshot.calculationVersion(), snapshot.generation(), snapshot.totalValueKrw(),
                            snapshot.knownValueKrw(), snapshot.status().name(), snapshot.freshness().name(),
                            snapshot.priceSource() == null ? null : snapshot.priceSource().name(),
                            utc(snapshot.priceAsOfMin()), utc(snapshot.priceAsOfMax()),
                            idsJson(snapshot.unknownAssetSlotIds()), idsJson(snapshot.excludedAssetSlotIds()))
                    .update();
        } catch (DuplicateKeyException e) {
            // 같은 입력을 다른 작업이 먼저 저장했다.
            return findByInputs(snapshot).orElseThrow(() -> e);
        }
        for (Item item : snapshot.items()) {
            jdbc.sql("""
                            INSERT INTO portfolio_snapshot_item (snapshot_id, target_key, value_krw,
                                target_weight_pct, current_weight_pct, drift_pp, drift_state)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(bytes(snapshot.id()), item.key().text(), item.valueKrw(), item.targetWeightPct(),
                            item.currentWeightPct(), item.driftPp(), item.state().name())
                    .update();
        }
        for (InputReference reference : snapshot.references()) {
            jdbc.sql("""
                            INSERT INTO valuation_input_reference (snapshot_id, reference_type, reference_id,
                                source_as_of, generation)
                            VALUES (?, ?, ?, ?, ?)
                            """)
                    .params(bytes(snapshot.id()), reference.type(), bytes(reference.id()),
                            utc(reference.sourceAsOf()), reference.generation())
                    .update();
        }
        return snapshot.id();
    }

    private Optional<UUID> findByInputs(NewSnapshot snapshot) {
        return jdbc.sql("""
                        SELECT id FROM portfolio_snapshot
                        WHERE portfolio_id = ? AND input_hash = ? AND plan_version_id <=> ?
                          AND calculation_version = ?
                        """)
                .params(bytes(snapshot.portfolioId()), snapshot.inputHash(), bytes(snapshot.planVersionId()),
                        snapshot.calculationVersion())
                .query((rs, rowNum) -> UuidV7.fromBytes(rs.getBytes(1)))
                .optional();
    }

    @Override
    public boolean advanceCurrentSnapshot(UUID portfolioId, UUID snapshotId, long generation) {
        // 비교와 갱신을 한 문장으로 한다. 지금 포인터보다 오래된 입력으로 만든 결과는 포인터를 되돌리지 못한다.
        return jdbc.sql("""
                        UPDATE portfolio p
                        SET p.current_snapshot_id = ?
                        WHERE p.id = ?
                          AND (p.current_snapshot_id IS NULL
                               OR (SELECT c.generation FROM portfolio_snapshot c WHERE c.id = p.current_snapshot_id)
                                  <= ?)
                        """)
                .params(bytes(snapshotId), bytes(portfolioId), generation)
                .update() == 1;
    }

    @Override
    public Optional<SnapshotRow> findSnapshot(UUID snapshotId, UUID portfolioId) {
        return jdbc.sql(SNAPSHOT_SELECT + " WHERE s.id = ? AND s.portfolio_id = ?")
                .params(bytes(snapshotId), bytes(portfolioId))
                .query(JdbcSnapshotStore::snapshot)
                .optional();
    }

    @Override
    public List<Item> itemsOf(UUID snapshotId) {
        return jdbc.sql("""
                        SELECT target_key, value_krw, target_weight_pct, current_weight_pct, drift_pp, drift_state
                        FROM portfolio_snapshot_item WHERE snapshot_id = ? ORDER BY target_key
                        """)
                .param(bytes(snapshotId))
                .query((rs, rowNum) -> new Item(
                        TargetKey.parse(rs.getString("target_key")),
                        rs.getBigDecimal("value_krw"),
                        rs.getBigDecimal("target_weight_pct"),
                        rs.getBigDecimal("current_weight_pct"),
                        rs.getBigDecimal("drift_pp"),
                        null,
                        DriftState.valueOf(rs.getString("drift_state"))))
                .list();
    }

    @Override
    public List<InputReference> referencesOf(UUID snapshotId) {
        return jdbc.sql("""
                        SELECT reference_type, reference_id, source_as_of, generation
                        FROM valuation_input_reference WHERE snapshot_id = ? ORDER BY reference_type, reference_id
                        """)
                .param(bytes(snapshotId))
                .query((rs, rowNum) -> new InputReference(
                        rs.getString("reference_type"),
                        uuid(rs, "reference_id"),
                        instant(rs, "source_as_of"),
                        rs.getObject("generation", Long.class)))
                .list();
    }

    @Override
    public List<SnapshotRow> listSnapshots(UUID portfolioId, int limit) {
        return jdbc.sql(SNAPSHOT_SELECT + " WHERE s.portfolio_id = ? ORDER BY s.valuation_at DESC, s.id DESC LIMIT ?")
                .params(bytes(portfolioId), limit)
                .query(JdbcSnapshotStore::snapshot)
                .list();
    }

    @Override
    public int redactSnapshotsOfAccount(UUID accountId, String reason, Instant now) {
        byte[] account = bytes(accountId);
        List<byte[]> snapshots = jdbc.sql("""
                        SELECT DISTINCT snapshot_id FROM valuation_input_reference
                        WHERE reference_type = 'ACCOUNT' AND reference_id = ?
                        """)
                .param(account)
                .query(byte[].class)
                .list();
        int redacted = 0;
        if (!snapshots.isEmpty()) {
            // 허용된 유일한 UPDATE: 금액·비중·이탈만 비운다. 평가 시각·계획 버전·상태는 그대로 둔다.
            redacted = jdbc.sql("""
                            UPDATE portfolio_snapshot
                            SET total_value_krw = NULL, known_value_krw = NULL, redaction_reason = :reason,
                                redacted_at = :now
                            WHERE id IN (:ids) AND redaction_reason IS NULL
                            """)
                    .param("reason", reason)
                    .param("now", utc(now))
                    .param("ids", snapshots)
                    .update();
            jdbc.sql("""
                            UPDATE portfolio_snapshot_item
                            SET value_krw = NULL, current_weight_pct = NULL, drift_pp = NULL
                            WHERE snapshot_id IN (:ids)
                            """)
                    .param("ids", snapshots)
                    .update();
        }
        // 삭제되는 계좌·슬롯·배정을 가리키는 참조는 남기지 않는다.
        jdbc.sql("""
                        DELETE r FROM valuation_input_reference r
                        JOIN portfolio_allocation a ON a.id = r.reference_id
                        JOIN asset_slot s ON s.id = a.asset_slot_id
                        WHERE r.reference_type = 'ALLOCATION' AND s.account_id = ?
                        """)
                .param(account)
                .update();
        jdbc.sql("""
                        DELETE r FROM valuation_input_reference r JOIN asset_slot s ON s.id = r.reference_id
                        WHERE r.reference_type = 'ASSET_SLOT' AND s.account_id = ?
                        """)
                .param(account)
                .update();
        jdbc.sql("DELETE FROM valuation_input_reference WHERE reference_type = 'ACCOUNT' AND reference_id = ?")
                .param(account)
                .update();
        return redacted;
    }

    // --- 변환 ---

    private static AllocatedHolding holding(ResultSet rs, int rowNum) throws SQLException {
        java.math.BigDecimal quantity = rs.getBigDecimal("quantity");
        return new AllocatedHolding(
                uuid(rs, "allocation_id"),
                uuid(rs, "slot_id"),
                uuid(rs, "account_id"),
                rs.getLong("ledger_generation"),
                SlotKind.valueOf(rs.getString("kind")),
                uuid(rs, "instrument_id"),
                rs.getString("currency"),
                rs.getBigDecimal("allocated_quantity"),
                rs.getBigDecimal("allocated_cost"),
                null)
                .ofHolding(quantity == null ? java.math.BigDecimal.ZERO : quantity);
    }

    /** 열 순서: 키, 스냅샷 id, generation, 값, as_of, price_source[, last_success_at, last_failure_at]. */
    private static QuoteRef quoteRef(ResultSet rs, boolean current) throws SQLException {
        Instant asOf = rs.getObject(5, java.time.LocalDateTime.class).toInstant(java.time.ZoneOffset.UTC);
        Instant lastSuccess = null;
        Instant lastFailure = null;
        if (current) {
            java.time.LocalDateTime success = rs.getObject(7, java.time.LocalDateTime.class);
            java.time.LocalDateTime failure = rs.getObject(8, java.time.LocalDateTime.class);
            lastSuccess = success == null ? null : success.toInstant(java.time.ZoneOffset.UTC);
            lastFailure = failure == null ? null : failure.toInstant(java.time.ZoneOffset.UTC);
        }
        return new QuoteRef(
                UuidV7.fromBytes(rs.getBytes(2)),
                rs.getLong(3),
                new Quote(rs.getBigDecimal(4), asOf, PriceSource.valueOf(rs.getString(6)), lastSuccess, lastFailure));
    }

    private static SnapshotRow snapshot(ResultSet rs, int rowNum) throws SQLException {
        String source = rs.getString("price_source");
        return new SnapshotRow(
                uuid(rs, "id"),
                uuid(rs, "portfolio_id"),
                instant(rs, "valuation_at"),
                instant(rs, "created_at"),
                uuid(rs, "plan_version_id"),
                rs.getObject("version_no", Integer.class),
                rs.getString("input_hash"),
                rs.getLong("generation"),
                rs.getBigDecimal("total_value_krw"),
                rs.getBigDecimal("known_value_krw"),
                CalculationStatus.valueOf(rs.getString("calculation_status")),
                Freshness.valueOf(rs.getString("freshness")),
                source == null ? null : PriceSource.valueOf(source),
                instant(rs, "price_as_of_min"),
                instant(rs, "price_as_of_max"),
                idsFromJson(rs.getString("unknown_ids")),
                idsFromJson(rs.getString("excluded_ids")),
                rs.getString("redaction_reason"),
                instant(rs, "redacted_at"));
    }

    private static String idsJson(List<UUID> ids) {
        return JSON.writeValueAsString(ids.stream().map(UUID::toString).toList());
    }

    private static List<UUID> idsFromJson(String json) {
        List<UUID> ids = new ArrayList<>();
        if (json != null) {
            JSON.readTree(json).forEach(node -> ids.add(UUID.fromString(node.asString())));
        }
        return ids;
    }
}
