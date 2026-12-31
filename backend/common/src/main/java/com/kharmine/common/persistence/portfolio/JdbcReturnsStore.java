package com.kharmine.common.persistence.portfolio;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.portfolio.ReturnsStore;
import com.kharmine.common.domain.ledger.EntryType;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link ReturnsStore}의 명시적 SQL 구현. */
@Repository
class JdbcReturnsStore implements ReturnsStore {

    private final JdbcClient jdbc;

    JdbcReturnsStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AllocationSpan> allocations(UUID portfolioId) {
        return jdbc.sql("""
                        SELECT s.id AS slot_id, s.kind, s.instrument_id, COALESCE(i.currency, s.cash_currency) AS currency,
                               i.venue_mic, i.symbol, i.name, a.quantity, a.valid_from, a.valid_to
                        FROM portfolio_allocation a
                        JOIN asset_slot s ON s.id = a.asset_slot_id
                        LEFT JOIN instrument i ON i.id = s.instrument_id
                        WHERE a.portfolio_id = ?
                        ORDER BY a.valid_from, a.id
                        """)
                .param(bytes(portfolioId))
                .query((rs, rowNum) -> new AllocationSpan(
                        uuid(rs, "slot_id"), "CASH".equals(rs.getString("kind")), uuid(rs, "instrument_id"),
                        rs.getString("venue_mic"), rs.getString("currency"), rs.getString("symbol"), rs.getString("name"),
                        rs.getBigDecimal("quantity"), instant(rs, "valid_from"), instant(rs, "valid_to")))
                .list();
    }

    @Override
    public List<TradeLine> lines(Collection<UUID> assetSlotIds) {
        if (assetSlotIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT s.id AS slot_id, r.entry_type, r.trade_date, r.quantity, r.unit_price, r.cash_amount,
                               e.created_at
                        FROM asset_slot s
                        JOIN ledger_entry e ON e.account_id = s.account_id AND e.deleted = FALSE
                        JOIN ledger_entry_revision r ON r.id = e.current_revision_id
                        WHERE s.id IN (:slots)
                          AND ((s.kind = 'SECURITY' AND r.instrument_id = s.instrument_id)
                            OR (s.kind = 'CASH' AND r.instrument_id IS NULL AND r.currency = s.cash_currency
                                AND r.entry_type IN ('CASH_IN', 'CASH_OUT')))
                        ORDER BY r.trade_date, e.created_at, e.id
                        """)
                .param("slots", bytes(assetSlotIds))
                .query((rs, rowNum) -> new TradeLine(
                        uuid(rs, "slot_id"), EntryType.valueOf(rs.getString("entry_type")),
                        rs.getObject("trade_date", LocalDate.class), rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("unit_price"), rs.getBigDecimal("cash_amount"), instant(rs, "created_at")))
                .list();
    }
}
