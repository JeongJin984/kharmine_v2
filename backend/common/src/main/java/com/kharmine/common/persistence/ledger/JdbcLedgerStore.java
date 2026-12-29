package com.kharmine.common.persistence.ledger;

import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.ledger.SlotKind;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link LedgerStore}의 명시적 SQL 구현. 사용자 자원 조회에는 항상 소유자 조건이 들어간다. */
@Repository
class JdbcLedgerStore implements LedgerStore {

    private static final String ACCOUNT_COLUMNS = """
            id, owner_user_id, name, institution_label, memo, trade_affects_cash_default, status, kind,
            ledger_generation, version, created_at
            """;

    private static final String LINE_COLUMNS = """
            r.entry_type, r.trade_date, r.instrument_id, r.currency, r.quantity, r.unit_price, r.fee_amount,
            r.tax_amount, r.cash_amount, r.affects_cash, r.adjustment_target, r.note
            """;

    private static final String ENTRY_SELECT = "SELECT e.id AS entry_id, e.account_id, e.version, e.deleted, "
            + "e.created_at AS entry_created_at, r.revision_no, r.created_at AS revised_at, " + LINE_COLUMNS
            + " FROM ledger_entry e JOIN ledger_entry_revision r ON r.id = e.current_revision_id ";

    private final JdbcClient jdbc;
    private final Ids ids;

    JdbcLedgerStore(JdbcClient jdbc, Ids ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    // --- 계좌 ---

    @Override
    public void lockOwner(UUID ownerUserId) {
        jdbc.sql("SELECT id FROM app_user WHERE id = ? FOR UPDATE").param(bytes(ownerUserId)).query(byte[].class).list();
    }

    @Override
    public int countActiveAccounts(UUID ownerUserId) {
        return jdbc.sql("SELECT COUNT(*) FROM asset_account WHERE owner_user_id = ? AND status = 'ACTIVE'")
                .param(bytes(ownerUserId))
                .query(Integer.class)
                .single();
    }

    @Override
    public void insertAccount(AccountRow account) {
        jdbc.sql("""
                        INSERT INTO asset_account (id, created_at, updated_at, version, owner_user_id, name,
                            institution_label, memo, trade_affects_cash_default, status, kind, ledger_generation)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(account.id()), utc(account.createdAt()), utc(account.createdAt()), account.version(),
                        bytes(account.ownerUserId()), account.name(), account.institutionLabel(), account.memo(),
                        account.tradeAffectsCashDefault(), account.status().name(), account.kind().name(),
                        account.ledgerGeneration())
                .update();
    }

    @Override
    public Optional<AccountRow> findAccount(UUID accountId, UUID ownerUserId) {
        return jdbc.sql("SELECT " + ACCOUNT_COLUMNS + " FROM asset_account WHERE id = ? AND owner_user_id = ?")
                .params(bytes(accountId), bytes(ownerUserId))
                .query(JdbcLedgerStore::account)
                .optional();
    }

    @Override
    public Optional<AccountRow> lockAccount(UUID accountId, UUID ownerUserId) {
        return jdbc.sql("SELECT " + ACCOUNT_COLUMNS
                        + " FROM asset_account WHERE id = ? AND owner_user_id = ? FOR UPDATE")
                .params(bytes(accountId), bytes(ownerUserId))
                .query(JdbcLedgerStore::account)
                .optional();
    }

    @Override
    public List<AccountRow> listAccounts(UUID ownerUserId, AssetAccountStatus status) {
        String sql = "SELECT " + ACCOUNT_COLUMNS + " FROM asset_account WHERE owner_user_id = ?"
                + (status == null ? "" : " AND status = ?") + " ORDER BY created_at, id";
        List<Object> params = new ArrayList<>();
        params.add(bytes(ownerUserId));
        if (status != null) {
            params.add(status.name());
        }
        return jdbc.sql(sql).params(params).query(JdbcLedgerStore::account).list();
    }

    @Override
    public boolean updateAccount(AccountRow updated, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE asset_account
                        SET name = ?, institution_label = ?, memo = ?, trade_affects_cash_default = ?, status = ?,
                            version = version + 1, updated_at = ?
                        WHERE id = ? AND owner_user_id = ? AND version = ?
                        """)
                .params(updated.name(), updated.institutionLabel(), updated.memo(),
                        updated.tradeAffectsCashDefault(), updated.status().name(), utc(now), bytes(updated.id()),
                        bytes(updated.ownerUserId()), expectedVersion)
                .update() == 1;
    }

    @Override
    public long bumpLedgerGeneration(UUID accountId) {
        jdbc.sql("UPDATE asset_account SET ledger_generation = ledger_generation + 1 WHERE id = ?")
                .param(bytes(accountId))
                .update();
        return jdbc.sql("SELECT ledger_generation FROM asset_account WHERE id = ? FOR UPDATE")
                .param(bytes(accountId))
                .query(Long.class)
                .single();
    }

    @Override
    public void deleteAccountWithLedger(UUID accountId) {
        byte[] id = bytes(accountId);
        jdbc.sql("""
                        DELETE h FROM holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id
                        WHERE s.account_id = ?
                        """)
                .param(id)
                .update();
        jdbc.sql("DELETE FROM asset_slot WHERE account_id = ?").param(id).update();
        // 거래와 리비전이 서로를 가리키므로 포인터를 먼저 끊는다.
        jdbc.sql("UPDATE ledger_entry SET current_revision_id = NULL WHERE account_id = ?").param(id).update();
        jdbc.sql("""
                        DELETE r FROM ledger_entry_revision r JOIN ledger_entry e ON e.id = r.entry_id
                        WHERE e.account_id = ?
                        """)
                .param(id)
                .update();
        jdbc.sql("DELETE FROM ledger_entry WHERE account_id = ?").param(id).update();
        jdbc.sql("DELETE FROM asset_account WHERE id = ?").param(id).update();
    }

    // --- 종목 ---

    @Override
    public Optional<InstrumentRow> findInstrument(UUID instrumentId) {
        return jdbc.sql("""
                        SELECT id, venue_mic, symbol, currency, asset_type, name, isin, fractional_allowed
                        FROM instrument WHERE id = ? AND valid_to IS NULL
                        """)
                .param(bytes(instrumentId))
                .query(JdbcLedgerStore::instrument)
                .optional();
    }

    @Override
    public List<InstrumentRow> findInstruments(java.util.Collection<UUID> instrumentIds) {
        if (instrumentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT id, venue_mic, symbol, currency, asset_type, name, isin, fractional_allowed
                        FROM instrument WHERE id IN (:ids)
                        """)
                .param("ids", instrumentIds.stream().map(id -> bytes(id)).toList())
                .query(JdbcLedgerStore::instrument)
                .list();
    }

    @Override
    public List<InstrumentRow> searchInstruments(String market, String query, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, venue_mic, symbol, currency, asset_type, name, isin, fractional_allowed
                FROM instrument WHERE valid_to IS NULL
                  -- 실제 시세를 쓰는 동안에는 모의 제공자의 가상 종목을 고를 수 없다.
                  AND NOT EXISTS (
                      SELECT 1 FROM provider_instrument_map m JOIN market_data_provider p ON p.id = m.provider_id
                      WHERE m.instrument_id = instrument.id AND p.mode = 'MOCK' AND p.active = FALSE)
                """);
        List<Object> params = new ArrayList<>();
        if (market != null && !market.isBlank()) {
            sql.append(" AND venue_mic = ?");
            params.add(market.strip());
        }
        String order = " ORDER BY venue_mic, symbol LIMIT ?";
        if (query != null && !query.isBlank()) {
            // LIKE 특수문자는 글자 그대로 찾는다.
            String escaped = query.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            // 코드는 대문자로 저장되고 대소문자를 구분하므로 tsla로 찾아도 나오게 바꿔서 비교한다.
            String symbol = escaped.toUpperCase(Locale.ROOT);
            sql.append(" AND (symbol LIKE ? OR name LIKE ?)");
            params.add(symbol + "%");
            params.add("%" + escaped + "%");
            // 코드·이름이 같은 종목, 앞부분이 같은 종목, 이름에 들어 있는 종목 순. 제한에 걸려도 찾는 종목이 빠지지 않는다.
            order = " ORDER BY CASE WHEN symbol = ? OR name = ? THEN 0 WHEN symbol LIKE ? THEN 1"
                    + " WHEN name LIKE ? THEN 2 ELSE 3 END, venue_mic, symbol LIMIT ?";
            params.add(query.strip().toUpperCase(Locale.ROOT));
            params.add(query.strip());
            params.add(symbol + "%");
            params.add(escaped + "%");
        }
        sql.append(order);
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(JdbcLedgerStore::instrument).list();
    }

    // --- 거래 ---

    @Override
    public void insertEntry(UUID entryId, UUID ownerUserId, UUID accountId, Instant now) {
        jdbc.sql("""
                        INSERT INTO ledger_entry (id, created_at, updated_at, version, owner_user_id, account_id,
                            current_revision_id, deleted)
                        VALUES (?, ?, ?, 0, ?, ?, NULL, FALSE)
                        """)
                .params(bytes(entryId), utc(now), utc(now), bytes(ownerUserId), bytes(accountId))
                .update();
    }

    @Override
    public void insertRevision(
            UUID revisionId, UUID entryId, int revisionNo, LedgerLine line, UUID createdBy, Instant now) {
        jdbc.sql("""
                        INSERT INTO ledger_entry_revision (id, entry_id, revision_no, entry_type, trade_date,
                            instrument_id, currency, quantity, unit_price, fee_amount, tax_amount, cash_amount,
                            affects_cash, adjustment_target, note, created_by, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(revisionId), bytes(entryId), revisionNo, line.type().name(), line.tradeDate(),
                        bytes(line.instrumentId()), line.currency(), line.quantity(), line.unitPrice(),
                        line.feeAmount(), line.taxAmount(), line.cashAmount(), line.affectsCash(),
                        line.adjustmentTarget(), line.note(), bytes(createdBy), utc(now))
                .update();
    }

    @Override
    public boolean pointEntry(UUID entryId, UUID revisionId, boolean deleted, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE ledger_entry
                        SET current_revision_id = ?, deleted = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ?
                        """)
                .params(bytes(revisionId), deleted, utc(now), bytes(entryId), expectedVersion)
                .update() == 1;
    }

    @Override
    public Optional<EntryRow> findEntry(UUID entryId, UUID ownerUserId) {
        return jdbc.sql(ENTRY_SELECT + "WHERE e.id = ? AND e.owner_user_id = ?")
                .params(bytes(entryId), bytes(ownerUserId))
                .query(JdbcLedgerStore::entry)
                .optional();
    }

    @Override
    public Optional<EntryRow> lockEntry(UUID entryId, UUID ownerUserId) {
        return jdbc.sql(ENTRY_SELECT + "WHERE e.id = ? AND e.owner_user_id = ? FOR UPDATE")
                .params(bytes(entryId), bytes(ownerUserId))
                .query(JdbcLedgerStore::entry)
                .optional();
    }

    @Override
    public List<EntryRow> revisions(UUID entryId, UUID ownerUserId) {
        return jdbc.sql("SELECT e.id AS entry_id, e.account_id, e.version, "
                        + "(e.deleted AND r.id = e.current_revision_id) AS deleted, e.created_at AS entry_created_at, "
                        + "r.revision_no, r.created_at AS revised_at, " + LINE_COLUMNS
                        + " FROM ledger_entry e JOIN ledger_entry_revision r ON r.entry_id = e.id "
                        + "WHERE e.id = ? AND e.owner_user_id = ? ORDER BY r.revision_no")
                .params(bytes(entryId), bytes(ownerUserId))
                .query(JdbcLedgerStore::entry)
                .list();
    }

    @Override
    public List<LedgerLine> currentSecurityLines(UUID accountId, UUID instrumentId) {
        return jdbc.sql("SELECT " + LINE_COLUMNS + """
                         FROM ledger_entry e JOIN ledger_entry_revision r ON r.id = e.current_revision_id
                        WHERE e.account_id = ? AND e.deleted = FALSE AND r.instrument_id = ?
                        ORDER BY r.trade_date, e.created_at, e.id
                        """)
                .params(bytes(accountId), bytes(instrumentId))
                .query(JdbcLedgerStore::line)
                .list();
    }

    @Override
    public List<LedgerLine> currentCashLines(UUID accountId, String currency) {
        return jdbc.sql("SELECT " + LINE_COLUMNS + """
                         FROM ledger_entry e JOIN ledger_entry_revision r ON r.id = e.current_revision_id
                        WHERE e.account_id = ? AND e.deleted = FALSE AND r.currency = ?
                        """)
                .params(bytes(accountId), currency)
                .query(JdbcLedgerStore::line)
                .list();
    }

    @Override
    public List<LedgerLine> linesAt(UUID accountId, Instant at) {
        return jdbc.sql("SELECT " + LINE_COLUMNS + """
                         FROM ledger_entry e JOIN ledger_entry_revision r ON r.entry_id = e.id
                        WHERE e.account_id = ?
                          AND r.revision_no = (SELECT MAX(r2.revision_no) FROM ledger_entry_revision r2
                                               WHERE r2.entry_id = e.id AND r2.created_at <= ?)
                          AND NOT (e.deleted AND r.id = e.current_revision_id)
                        """)
                .params(bytes(accountId), utc(at))
                .query(JdbcLedgerStore::line)
                .list();
    }

    @Override
    public List<EntryRow> listEntries(UUID ownerUserId, EntryFilter filter, EntryPosition after, int limit) {
        StringBuilder sql = new StringBuilder(ENTRY_SELECT).append("WHERE e.owner_user_id = ? AND e.deleted = FALSE");
        List<Object> params = new ArrayList<>();
        params.add(bytes(ownerUserId));
        if (filter.accountId() != null) {
            sql.append(" AND e.account_id = ?");
            params.add(bytes(filter.accountId()));
        }
        if (filter.instrumentId() != null) {
            sql.append(" AND r.instrument_id = ?");
            params.add(bytes(filter.instrumentId()));
        }
        if (filter.entryType() != null) {
            sql.append(" AND r.entry_type = ?");
            params.add(filter.entryType().name());
        }
        if (filter.fromInclusive() != null) {
            sql.append(" AND r.trade_date >= ?");
            params.add(filter.fromInclusive());
        }
        if (filter.toExclusive() != null) {
            sql.append(" AND r.trade_date < ?");
            params.add(filter.toExclusive());
        }
        if (after != null) {
            sql.append(" AND (r.trade_date, e.created_at, e.id) < (?, ?, ?)");
            params.add(after.tradeDate());
            params.add(utc(after.createdAt()));
            params.add(bytes(after.entryId()));
        }
        sql.append(" ORDER BY r.trade_date DESC, e.created_at DESC, e.id DESC LIMIT ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(JdbcLedgerStore::entry).list();
    }

    // --- 슬롯·보유 ---

    @Override
    public UUID ensureSlot(
            UUID ownerUserId, UUID accountId, SlotKind kind, UUID instrumentId, String currency, Instant now) {
        Optional<UUID> existing = findSlot(accountId, kind, instrumentId, currency);
        if (existing.isPresent()) {
            return existing.get();
        }
        UUID id = ids.next();
        try {
            jdbc.sql("""
                            INSERT INTO asset_slot (id, owner_user_id, account_id, kind, instrument_id, cash_currency,
                                created_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(bytes(id), bytes(ownerUserId), bytes(accountId), kind.name(), bytes(instrumentId),
                            kind == SlotKind.CASH ? currency : null, utc(now))
                    .update();
            return id;
        } catch (DuplicateKeyException e) {
            return findSlot(accountId, kind, instrumentId, currency).orElseThrow(() -> e);
        }
    }

    private Optional<UUID> findSlot(UUID accountId, SlotKind kind, UUID instrumentId, String currency) {
        return (kind == SlotKind.SECURITY
                        ? jdbc.sql("SELECT id FROM asset_slot WHERE account_id = ? AND instrument_id = ?")
                                .params(bytes(accountId), bytes(instrumentId))
                        : jdbc.sql("SELECT id FROM asset_slot WHERE account_id = ? AND cash_currency = ?")
                                .params(bytes(accountId), currency))
                .query((rs, rowNum) -> UuidV7.fromBytes(rs.getBytes(1)))
                .optional();
    }

    @Override
    public void upsertHolding(
            UUID assetSlotId, BigDecimal quantity, BigDecimal averageCost, long ledgerGeneration,
            LocalDate lastEntryDate) {
        jdbc.sql("""
                        INSERT INTO holding_current (asset_slot_id, quantity, average_cost, ledger_generation,
                            last_entry_date)
                        VALUES (?, ?, ?, ?, ?) AS new
                        ON DUPLICATE KEY UPDATE quantity = new.quantity, average_cost = new.average_cost,
                            ledger_generation = new.ledger_generation, last_entry_date = new.last_entry_date
                        """)
                .params(bytes(assetSlotId), quantity, averageCost, ledgerGeneration, lastEntryDate)
                .update();
    }

    @Override
    public List<HoldingRow> holdings(UUID ownerUserId, UUID accountId) {
        String sql = """
                SELECT s.id AS slot_id, s.account_id, s.kind, s.instrument_id, i.symbol, i.name AS instrument_name,
                       i.venue_mic, COALESCE(i.currency, s.cash_currency) AS currency, h.quantity, h.average_cost,
                       h.last_entry_date
                FROM asset_slot s
                JOIN holding_current h ON h.asset_slot_id = s.id
                LEFT JOIN instrument i ON i.id = s.instrument_id
                WHERE s.owner_user_id = ?
                """ + (accountId == null ? "" : " AND s.account_id = ?")
                + " ORDER BY s.account_id, s.kind DESC, i.symbol, s.cash_currency";
        List<Object> params = new ArrayList<>();
        params.add(bytes(ownerUserId));
        if (accountId != null) {
            params.add(bytes(accountId));
        }
        return jdbc.sql(sql)
                .params(params)
                .query((rs, rowNum) -> new HoldingRow(
                        uuid(rs, "slot_id"),
                        uuid(rs, "account_id"),
                        SlotKind.valueOf(rs.getString("kind")),
                        uuid(rs, "instrument_id"),
                        rs.getString("symbol"),
                        rs.getString("instrument_name"),
                        rs.getString("venue_mic"),
                        rs.getString("currency"),
                        rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("average_cost"),
                        rs.getObject("last_entry_date", LocalDate.class)))
                .list();
    }

    @Override
    public List<SlotRef> slotsOfAccount(UUID accountId) {
        return jdbc.sql("SELECT id, kind, instrument_id, cash_currency FROM asset_slot WHERE account_id = ?")
                .param(bytes(accountId))
                .query((rs, rowNum) -> new SlotRef(
                        uuid(rs, "id"), SlotKind.valueOf(rs.getString("kind")), uuid(rs, "instrument_id"),
                        rs.getString("cash_currency")))
                .list();
    }

    @Override
    public Optional<BigDecimal> cachedQuantity(UUID assetSlotId) {
        return jdbc.sql("SELECT quantity FROM holding_current WHERE asset_slot_id = ?")
                .param(bytes(assetSlotId))
                .query(BigDecimal.class)
                .optional();
    }

    // --- 변환 ---

    private static AccountRow account(ResultSet rs, int rowNum) throws SQLException {
        return new AccountRow(
                uuid(rs, "id"),
                uuid(rs, "owner_user_id"),
                rs.getString("name"),
                rs.getString("institution_label"),
                rs.getString("memo"),
                rs.getBoolean("trade_affects_cash_default"),
                AssetAccountStatus.valueOf(rs.getString("status")),
                AssetAccountKind.valueOf(rs.getString("kind")),
                rs.getLong("ledger_generation"),
                rs.getInt("version"),
                instant(rs, "created_at"));
    }

    private static InstrumentRow instrument(ResultSet rs, int rowNum) throws SQLException {
        return new InstrumentRow(
                uuid(rs, "id"),
                rs.getString("venue_mic"),
                rs.getString("symbol"),
                rs.getString("currency"),
                rs.getString("asset_type"),
                rs.getString("name"),
                rs.getString("isin"),
                rs.getBoolean("fractional_allowed"));
    }

    private static EntryRow entry(ResultSet rs, int rowNum) throws SQLException {
        return new EntryRow(
                uuid(rs, "entry_id"),
                uuid(rs, "account_id"),
                rs.getInt("version"),
                rs.getBoolean("deleted"),
                rs.getInt("revision_no"),
                line(rs, rowNum),
                instant(rs, "entry_created_at"),
                instant(rs, "revised_at"));
    }

    private static LedgerLine line(ResultSet rs, int rowNum) throws SQLException {
        return new LedgerLine(
                EntryType.valueOf(rs.getString("entry_type")),
                rs.getObject("trade_date", LocalDate.class),
                uuid(rs, "instrument_id"),
                rs.getString("currency"),
                rs.getBigDecimal("quantity"),
                rs.getBigDecimal("unit_price"),
                rs.getBigDecimal("fee_amount"),
                rs.getBigDecimal("tax_amount"),
                rs.getBigDecimal("cash_amount"),
                rs.getBoolean("affects_cash"),
                rs.getBigDecimal("adjustment_target"),
                rs.getString("note"));
    }

    private static byte[] bytes(UUID id) {
        return id == null ? null : UuidV7.toBytes(id);
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        byte[] value = rs.getBytes(column);
        return value == null ? null : UuidV7.fromBytes(value);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
}
