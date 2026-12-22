package com.kharmine.common.persistence.community;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.community.BadgeStore;
import com.kharmine.common.domain.community.BadgeRules.BadgeCode;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link BadgeStore}의 명시적 SQL 구현. */
@Repository
class JdbcBadgeStore implements BadgeStore {

    private final JdbcClient jdbc;

    JdbcBadgeStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Preference> findPreference(UUID userId) {
        return Optional.ofNullable(preferences(List.of(userId)).get(userId));
    }

    @Override
    public Preference lockPreference(UUID userId, Instant now) {
        jdbc.sql("INSERT IGNORE INTO badge_preference (user_id, enabled, consent_version, version) VALUES (?, FALSE, 0, 0)")
                .param(bytes(userId))
                .update();
        jdbc.sql("SELECT user_id FROM badge_preference WHERE user_id = ? FOR UPDATE")
                .param(bytes(userId))
                .query(byte[].class)
                .single();
        return findPreference(userId).orElseThrow();
    }

    @Override
    public boolean updatePreference(UUID userId, boolean enabled, int consentVersion, int expectedVersion) {
        return jdbc.sql("""
                        UPDATE badge_preference SET enabled = ?, consent_version = ?, version = version + 1
                        WHERE user_id = ? AND version = ?
                        """)
                .params(enabled, consentVersion, bytes(userId), expectedVersion)
                .update() == 1;
    }

    @Override
    public void replaceHiddenInstruments(UUID userId, Collection<UUID> instrumentIds) {
        jdbc.sql("DELETE FROM badge_hidden_instrument WHERE user_id = ?").param(bytes(userId)).update();
        for (UUID instrumentId : instrumentIds) {
            jdbc.sql("INSERT INTO badge_hidden_instrument (user_id, instrument_id) VALUES (?, ?)")
                    .params(bytes(userId), bytes(instrumentId))
                    .update();
        }
    }

    @Override
    public void replaceSnapshots(UUID userId, List<SnapshotRow> snapshots, UUID... ids) {
        deleteSnapshots(userId);
        for (int i = 0; i < snapshots.size(); i++) {
            SnapshotRow row = snapshots.get(i);
            jdbc.sql("""
                            INSERT INTO badge_snapshot (id, user_id, instrument_id, badge_code, calculated_at,
                                valid_until, consent_version, ledger_generation, price_source)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(bytes(ids[i]), bytes(userId), bytes(row.instrumentId()), row.code().name(),
                            utc(row.calculatedAt()), utc(row.validUntil()), row.consentVersion(),
                            row.ledgerGeneration(), row.priceSource() == null ? null : row.priceSource().name())
                    .update();
        }
    }

    @Override
    public void deleteSnapshots(UUID userId) {
        jdbc.sql("DELETE FROM badge_snapshot WHERE user_id = ?").param(bytes(userId)).update();
    }

    @Override
    public List<SnapshotRow> snapshots(Collection<UUID> userIds, Collection<UUID> instrumentIds) {
        if (userIds.isEmpty() || instrumentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT user_id, instrument_id, badge_code, calculated_at, valid_until, consent_version,
                               ledger_generation, price_source
                        FROM badge_snapshot WHERE user_id IN (:users) AND instrument_id IN (:instruments)
                        ORDER BY badge_code
                        """)
                .param("users", bytes(userIds))
                .param("instruments", bytes(instrumentIds))
                .query((rs, rowNum) -> {
                    String source = rs.getString("price_source");
                    return new SnapshotRow(
                            uuid(rs, "user_id"), uuid(rs, "instrument_id"),
                            BadgeCode.valueOf(rs.getString("badge_code")), instant(rs, "calculated_at"),
                            instant(rs, "valid_until"), rs.getInt("consent_version"),
                            rs.getLong("ledger_generation"), source == null ? null : PriceSource.valueOf(source));
                })
                .list();
    }

    @Override
    public Map<UUID, Preference> preferences(Collection<UUID> userIds) {
        Map<UUID, Preference> result = new HashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        Map<UUID, Set<UUID>> hidden = new HashMap<>();
        jdbc.sql("SELECT user_id, instrument_id FROM badge_hidden_instrument WHERE user_id IN (:users)")
                .param("users", bytes(userIds))
                .query(rs -> {
                    hidden.computeIfAbsent(uuid(rs, "user_id"), key -> new LinkedHashSet<>())
                            .add(uuid(rs, "instrument_id"));
                });
        jdbc.sql("SELECT user_id, enabled, consent_version, version FROM badge_preference WHERE user_id IN (:users)")
                .param("users", bytes(userIds))
                .query(rs -> {
                    UUID userId = uuid(rs, "user_id");
                    result.put(userId, new Preference(
                            userId, rs.getBoolean("enabled"), rs.getInt("consent_version"), rs.getInt("version"),
                            hidden.getOrDefault(userId, Set.of())));
                });
        return result;
    }

    @Override
    public Map<UUID, UserState> userStates(Collection<UUID> userIds) {
        Map<UUID, UserState> result = new HashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT u.id, (u.account_status = 'ACTIVE') AS active,
                               COALESCE((SELECT SUM(a.ledger_generation) FROM asset_account a
                                         WHERE a.owner_user_id = u.id AND a.status = 'ACTIVE'), 0) AS generation
                        FROM app_user u WHERE u.id IN (:users)
                        """)
                .param("users", bytes(userIds))
                .query(rs -> {
                    result.put(uuid(rs, "id"), new UserState(rs.getBoolean("active"), rs.getLong("generation")));
                });
        return result;
    }

    @Override
    public Set<UUID> enabledUsersHolding(Collection<UUID> instrumentIds, Collection<String> currencies) {
        if (instrumentIds.isEmpty() && currencies.isEmpty()) {
            return Set.of();
        }
        // 환율이 바뀌면 그 통화의 자산을 가진 사람의 분모가 달라진다.
        List<byte[]> instruments = instrumentIds.isEmpty() ? List.of(new byte[16]) : bytes(instrumentIds);
        List<String> codes = currencies.isEmpty() ? List.of("---") : List.copyOf(currencies);
        Set<UUID> users = new HashSet<>();
        jdbc.sql("""
                        SELECT DISTINCT s.owner_user_id
                        FROM asset_slot s
                        JOIN asset_account a ON a.id = s.account_id AND a.status = 'ACTIVE'
                        JOIN badge_preference p ON p.user_id = s.owner_user_id AND p.enabled = TRUE
                        LEFT JOIN instrument i ON i.id = s.instrument_id
                        WHERE s.instrument_id IN (:instruments)
                           OR COALESCE(i.currency, s.cash_currency) IN (:codes)
                        """)
                .param("instruments", instruments)
                .param("codes", codes)
                .query(byte[].class)
                .list()
                .forEach(row -> users.add(UuidV7.fromBytes(row)));
        return users;
    }
}
