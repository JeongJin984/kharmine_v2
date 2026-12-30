package com.kharmine.common.persistence.marketdata;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.marketdata.MarketDataAdminStore;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 시세 현황 읽기와 수동 매핑. 보유 테이블에서는 "보유 중인 종목이 있는가"만 보고 수량·사용자·보유자 수는 읽지 않는다.
 */
@Repository
class JdbcMarketDataAdminStore implements MarketDataAdminStore {

    /** 활성 계좌에서 0이 아닌 수량으로 보유 중인 종목(사용자·수량은 고르지 않는다). */
    private static final String HELD_INSTRUMENTS = """
            SELECT DISTINCT s.instrument_id
            FROM asset_slot s
            JOIN asset_account a ON a.id = s.account_id AND a.status = 'ACTIVE'
            JOIN holding_current h ON h.asset_slot_id = s.id AND h.quantity <> 0
            WHERE s.kind = 'SECURITY'
            """;

    private static final String PRICE_JOB_ATTEMPTS = """
            FROM job_task_attempt a
            JOIN job_task t ON t.id = a.task_id
            JOIN job_request r ON r.id = t.job_request_id
            WHERE r.job_type IN ('PRICE_SYNC', 'PRICE_REFRESH') AND r.dry_run = FALSE AND a.started_at >= ?
            """;

    private final JdbcClient jdbc;

    JdbcMarketDataAdminStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public ProviderStatus activeProvider() {
        return jdbc.sql("""
                        SELECT p.id, p.code, p.mode,
                               (SELECT MAX(last_success_at) FROM price_current) AS last_success_at,
                               (SELECT MAX(last_failure_at) FROM price_current) AS last_failure_at
                        FROM market_data_provider p WHERE p.active = TRUE ORDER BY p.code LIMIT 1
                        """)
                .query((rs, n) -> new ProviderStatus(
                        uuid(rs, "id"), rs.getString("code"), rs.getString("mode"), instant(rs, "last_success_at"),
                        instant(rs, "last_failure_at")))
                .single();
    }

    @Override
    public FetchTotals fetchTotals(Instant since) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(JSON_EXTRACT(a.counts, '$.target')), 0) AS target,
                               COALESCE(SUM(JSON_EXTRACT(a.counts, '$.success')), 0) AS success,
                               COALESCE(SUM(JSON_EXTRACT(a.counts, '$.failed')), 0) AS failed,
                               COALESCE(SUM(JSON_EXTRACT(a.counts, '$.skipped')), 0) AS skipped
                        """ + PRICE_JOB_ATTEMPTS)
                .param(utc(since))
                .query((rs, n) -> new FetchTotals(
                        rs.getInt("target"), rs.getInt("success"), rs.getInt("failed"), rs.getInt("skipped")))
                .single();
    }

    @Override
    public RefreshStats refreshStats(Instant since) {
        return jdbc.sql("""
                        SELECT (SELECT COUNT(*) FROM job_request
                                WHERE job_type = 'PRICE_REFRESH' AND created_at >= ?) AS requests,
                               (SELECT COUNT(*) FROM job_task t JOIN job_request r ON r.id = t.job_request_id
                                WHERE r.job_type IN ('PRICE_REFRESH', 'PRICE_SYNC') AND t.status = 'QUEUED') AS queued,
                               (SELECT MIN(t.created_at) FROM job_task t JOIN job_request r ON r.id = t.job_request_id
                                WHERE t.status = 'QUEUED' AND r.status IN ('QUEUED', 'RUNNING')) AS oldest
                        """)
                .param(utc(since))
                .query((rs, n) -> new RefreshStats(rs.getInt("requests"), rs.getInt("queued"), instant(rs, "oldest")))
                .single();
    }

    @Override
    public Map<String, Integer> errorCounts(Instant since) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT a.error_code, COUNT(*) AS n
                        FROM job_task_attempt a
                        JOIN job_task t ON t.id = a.task_id
                        JOIN job_request r ON r.id = t.job_request_id
                        WHERE r.job_type IN ('PRICE_SYNC', 'PRICE_REFRESH', 'INSTRUMENT_SYNC') AND a.started_at >= ?
                          AND a.error_code IS NOT NULL
                        GROUP BY a.error_code ORDER BY n DESC, a.error_code
                        """)
                .param(utc(since))
                .query((rs, n) -> counts.put(rs.getString("error_code"), rs.getInt("n")))
                .list();
        return counts;
    }

    @Override
    public Optional<Instant> lastErrorAt(String code, Instant since) {
        // MAX는 행이 없어도 NULL 한 줄을 돌려준다.
        return jdbc.sql("SELECT MAX(a.started_at) AS at " + PRICE_JOB_ATTEMPTS + " AND a.error_code = ?")
                .params(utc(since), code)
                .query((rs, n) -> Optional.ofNullable(instant(rs, "at")))
                .single();
    }

    @Override
    public List<StaleRow> stale(Instant staleBefore, int limit) {
        return jdbc.sql("""
                        SELECT x.* FROM (
                            SELECT i.id, i.venue_mic, i.symbol, i.name, s.as_of, c.last_success_at, c.last_failure_at
                            FROM price_current c
                            JOIN instrument i ON i.id = c.instrument_id
                            LEFT JOIN price_snapshot s ON s.id = c.price_snapshot_id
                            WHERE s.as_of IS NULL OR s.as_of < ?
                               OR (c.last_failure_at IS NOT NULL
                                   AND (c.last_success_at IS NULL OR c.last_failure_at > c.last_success_at))
                            UNION
                            SELECT i.id, i.venue_mic, i.symbol, i.name, NULL, NULL, NULL
                            FROM instrument i
                            WHERE i.id IN (""" + HELD_INSTRUMENTS + """
                            )
                              AND NOT EXISTS (SELECT 1 FROM price_current c
                                              WHERE c.instrument_id = i.id AND c.price_snapshot_id IS NOT NULL)
                        ) x
                        ORDER BY x.as_of IS NULL DESC, x.as_of, x.venue_mic, x.symbol
                        LIMIT ?
                        """)
                .params(utc(staleBefore), limit)
                .query((rs, n) -> new StaleRow(
                        uuid(rs, "id"), rs.getString("venue_mic"), rs.getString("symbol"), rs.getString("name"),
                        instant(rs, "as_of"), instant(rs, "last_success_at"), instant(rs, "last_failure_at"),
                        mappingStatus(uuid(rs, "id"))))
                .list();
    }

    private String mappingStatus(UUID instrumentId) {
        return jdbc.sql("""
                        SELECT status FROM instrument_mapping_issue WHERE instrument_id = ?
                        ORDER BY updated_at DESC LIMIT 1
                        """)
                .param(bytes(instrumentId))
                .query(String.class)
                .optional()
                .orElse(null);
    }

    @Override
    public List<UnmappedRow> unmapped(UUID providerId, int limit) {
        byte[] provider = bytes(providerId);
        return jdbc.sql("""
                        SELECT x.* FROM (
                            SELECT m.id AS issue_id, m.issue_type, m.instrument_id, i.venue_mic, i.symbol, i.name,
                                   m.provider_instrument_id, CAST(m.candidates AS CHAR) AS candidates, m.created_at
                            FROM instrument_mapping_issue m
                            LEFT JOIN instrument i ON i.id = m.instrument_id
                            WHERE m.provider_id = ? AND m.status = 'OPEN'
                            UNION ALL
                            SELECT NULL, 'UNMAPPED_INSTRUMENT', i.id, i.venue_mic, i.symbol, i.name, NULL, NULL, NULL
                            FROM instrument i
                            WHERE i.id IN (""" + HELD_INSTRUMENTS + """
                            )
                              AND NOT EXISTS (SELECT 1 FROM provider_instrument_map p
                                              WHERE p.provider_id = ? AND p.instrument_id = i.id AND p.valid_to IS NULL)
                              AND NOT EXISTS (SELECT 1 FROM instrument_mapping_issue m
                                              WHERE m.provider_id = ? AND m.instrument_id = i.id
                                                AND m.status IN ('OPEN', 'UNSUPPORTED'))
                        ) x
                        ORDER BY x.created_at IS NULL, x.created_at, x.venue_mic, x.symbol
                        LIMIT ?
                        """)
                .params(provider, provider, provider, limit)
                .query((rs, n) -> new UnmappedRow(
                        uuid(rs, "issue_id"), rs.getString("issue_type"), uuid(rs, "instrument_id"),
                        rs.getString("venue_mic"), rs.getString("symbol"), rs.getString("name"),
                        rs.getString("provider_instrument_id"), rs.getString("candidates"), instant(rs, "created_at")))
                .list();
    }

    @Override
    public List<ResolvedRow> recentlyResolved(UUID providerId, int limit) {
        return jdbc.sql("""
                        SELECT m.status, m.instrument_id, i.symbol, m.provider_instrument_id,
                               COALESCE(op.name, p.nickname) AS nickname, m.resolved_at
                        FROM instrument_mapping_issue m
                        LEFT JOIN instrument i ON i.id = m.instrument_id
                        LEFT JOIN public_profile p ON p.user_id = m.resolved_by
                        LEFT JOIN operator_account op ON op.id = m.resolved_by_operator_id
                        WHERE m.provider_id = ? AND m.status IN ('MAPPED', 'UNSUPPORTED')
                        ORDER BY m.resolved_at DESC LIMIT ?
                        """)
                .params(bytes(providerId), limit)
                .query((rs, n) -> new ResolvedRow(
                        rs.getString("status"), uuid(rs, "instrument_id"), rs.getString("symbol"),
                        rs.getString("provider_instrument_id"), rs.getString("nickname"), instant(rs, "resolved_at")))
                .list();
    }

    @Override
    public Optional<UUID> instrumentExists(UUID instrumentId) {
        return jdbc.sql("SELECT id FROM instrument WHERE id = ?").param(bytes(instrumentId))
                .query((rs, n) -> uuid(rs, "id")).optional();
    }

    @Override
    public Optional<UUID> instrumentMappedTo(UUID providerId, String providerInstrumentId) {
        return jdbc.sql("""
                        SELECT instrument_id FROM provider_instrument_map
                        WHERE provider_id = ? AND provider_instrument_id = ? AND valid_to IS NULL
                        """)
                .params(bytes(providerId), providerInstrumentId)
                .query((rs, n) -> uuid(rs, "instrument_id"))
                .optional();
    }

    @Override
    public Optional<String> currentProviderCode(UUID providerId, UUID instrumentId) {
        return jdbc.sql("""
                        SELECT MIN(provider_instrument_id) FROM provider_instrument_map
                        WHERE provider_id = ? AND instrument_id = ? AND valid_to IS NULL
                        """)
                .params(bytes(providerId), bytes(instrumentId))
                .query(String.class)
                .optional();
    }

    @Override
    public void remap(UUID providerId, UUID instrumentId, String providerInstrumentId, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        jdbc.sql("""
                        UPDATE provider_instrument_map SET valid_to = ?
                        WHERE provider_id = ? AND instrument_id = ? AND valid_to IS NULL
                        """)
                .params(today, bytes(providerId), bytes(instrumentId))
                .update();
        // 같은 날 같은 코드를 다시 연결하면 그 행을 다시 쓴다(고유 키: 제공자·코드·시작일).
        jdbc.sql("""
                        INSERT INTO provider_instrument_map (provider_id, provider_instrument_id, instrument_id, valid_from,
                            valid_to)
                        VALUES (?, ?, ?, ?, NULL)
                        ON DUPLICATE KEY UPDATE instrument_id = VALUES(instrument_id), valid_to = NULL
                        """)
                .params(bytes(providerId), providerInstrumentId, bytes(instrumentId), today)
                .update();
    }

    @Override
    public void resolve(UUID providerId, UUID instrumentId, String providerInstrumentId, String status,
            UUID resolverUserId, UUID newIssueId, Instant now) {
        // 연결하면 이전의 "지원 안 함"도 함께 닫는다(다시 평가에 넣는다). 지원 안 함으로 표시할 때는 열린 문제만 닫는다.
        String closable = "MAPPED".equals(status) ? "('OPEN', 'UNSUPPORTED')" : "('OPEN')";
        int updated = jdbc.sql("""
                        UPDATE instrument_mapping_issue
                        SET status = ?, resolved_by = NULL, resolved_by_operator_id = ?, resolved_at = ?, updated_at = ?,
                            version = version + 1,
                            provider_instrument_id = COALESCE(?, provider_instrument_id)
                        WHERE provider_id = ? AND instrument_id = ?
                        """ + " AND status IN " + closable)
                .params(status, bytes(resolverUserId), utc(now), utc(now), providerInstrumentId, bytes(providerId),
                        bytes(instrumentId))
                .update();
        if (updated == 0) {
            jdbc.sql("""
                            INSERT INTO instrument_mapping_issue (id, created_at, updated_at, version, provider_id,
                                issue_type, instrument_id, provider_instrument_id, candidates, status,
                                resolved_by_operator_id, resolved_at)
                            VALUES (?, ?, ?, 0, ?, 'UNMAPPED_INSTRUMENT', ?, ?, NULL, ?, ?, ?)
                            """)
                    .params(bytes(newIssueId), utc(now), utc(now), bytes(providerId), bytes(instrumentId),
                            providerInstrumentId, status, bytes(resolverUserId), utc(now))
                    .update();
        }
    }
}
