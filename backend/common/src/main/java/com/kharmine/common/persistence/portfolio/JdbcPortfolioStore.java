package com.kharmine.common.persistence.portfolio;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.TargetKey;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link PortfolioStore}의 명시적 SQL 구현. 사용자 자원 조회에는 항상 소유자 조건이 들어간다. */
@Repository
class JdbcPortfolioStore implements PortfolioStore {

    private static final String PORTFOLIO_COLUMNS = """
            id, owner_user_id, name, description, status, current_plan_version_id, current_snapshot_id,
            state_generation, held_real_assets, version, created_at
            """;

    private static final String ALLOCATION_COLUMNS = "id, portfolio_id, asset_slot_id, quantity, average_cost, "
            + "valid_from, valid_to, version";

    private static final String DRAFT_COLUMNS = """
            portfolio_id, base_plan_version_id, CAST(targets_json AS CHAR) AS targets_json, report_title,
            report_summary, thesis_markdown, change_reason, default_tolerance_pp, ai_written, version, updated_at
            """;

    private static final String PLAN_COLUMNS = """
            id, portfolio_id, version_no, effective_from, default_tolerance_pp, report_title, report_summary,
            body_object_key, body_sha256, body_chars, CAST(outline_json AS CHAR) AS outline_json, reading_minutes,
            change_reason, created_by
            """;

    private static final String REVIEW_SELECT = """
            SELECT r.id, r.portfolio_id, r.plan_version_id, v.version_no, r.reviewed_at, r.decision, r.supporting_md,
                   r.opposing_md, r.next_check_at, r.correction_of_review_id
            FROM portfolio_review r JOIN portfolio_plan_version v ON v.id = r.plan_version_id
            """;

    private final JdbcClient jdbc;

    JdbcPortfolioStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // --- 포트폴리오 ---

    @Override
    public int countNotArchived(UUID ownerUserId) {
        return jdbc.sql("SELECT COUNT(*) FROM portfolio WHERE owner_user_id = ? AND status <> 'ARCHIVED'")
                .param(bytes(ownerUserId))
                .query(Integer.class)
                .single();
    }

    @Override
    public void insertPortfolio(PortfolioRow portfolio) {
        jdbc.sql("""
                        INSERT INTO portfolio (id, created_at, updated_at, version, owner_user_id, name, description,
                            base_currency, status, current_plan_version_id, current_snapshot_id, state_generation)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'KRW', ?, NULL, NULL, ?)
                        """)
                .params(bytes(portfolio.id()), utc(portfolio.createdAt()), utc(portfolio.createdAt()),
                        portfolio.version(), bytes(portfolio.ownerUserId()), portfolio.name(), portfolio.description(),
                        portfolio.status().name(), portfolio.stateGeneration())
                .update();
    }

    @Override
    public Optional<PortfolioRow> findPortfolio(UUID portfolioId, UUID ownerUserId) {
        return jdbc.sql("SELECT " + PORTFOLIO_COLUMNS + " FROM portfolio WHERE id = ? AND owner_user_id = ?")
                .params(bytes(portfolioId), bytes(ownerUserId))
                .query(JdbcPortfolioStore::portfolio)
                .optional();
    }

    @Override
    public Optional<PortfolioRow> lockPortfolio(UUID portfolioId, UUID ownerUserId) {
        return jdbc.sql("SELECT " + PORTFOLIO_COLUMNS
                        + " FROM portfolio WHERE id = ? AND owner_user_id = ? FOR UPDATE")
                .params(bytes(portfolioId), bytes(ownerUserId))
                .query(JdbcPortfolioStore::portfolio)
                .optional();
    }

    @Override
    public Optional<PortfolioRow> lockPortfolioById(UUID portfolioId) {
        return jdbc.sql("SELECT " + PORTFOLIO_COLUMNS + " FROM portfolio WHERE id = ? FOR UPDATE")
                .param(bytes(portfolioId))
                .query(JdbcPortfolioStore::portfolio)
                .optional();
    }

    @Override
    public boolean ownerWithdrawn(UUID ownerUserId) {
        return jdbc.sql("SELECT COUNT(*) FROM app_user WHERE id = ? AND account_status = 'WITHDRAWN'")
                .param(bytes(ownerUserId))
                .query(Integer.class)
                .single() > 0;
    }

    @Override
    public List<PortfolioRow> listPortfolios(UUID ownerUserId) {
        return jdbc.sql("SELECT " + PORTFOLIO_COLUMNS
                        + " FROM portfolio WHERE owner_user_id = ? ORDER BY (status = 'ARCHIVED'), created_at, id")
                .param(bytes(ownerUserId))
                .query(JdbcPortfolioStore::portfolio)
                .list();
    }

    @Override
    public boolean updatePortfolio(
            UUID portfolioId, String name, String description, PortfolioStatus status, int expectedVersion,
            Instant now) {
        return jdbc.sql("""
                        UPDATE portfolio SET name = ?, description = ?, status = ?, version = version + 1,
                            updated_at = ?
                        WHERE id = ? AND version = ?
                        """)
                .params(name, description, status.name(), utc(now), bytes(portfolioId), expectedVersion)
                .update() == 1;
    }

    @Override
    public void bumpStateGeneration(UUID portfolioId) {
        jdbc.sql("UPDATE portfolio SET state_generation = state_generation + 1 WHERE id = ?")
                .param(bytes(portfolioId))
                .update();
    }

    @Override
    public void setCurrentPlan(UUID portfolioId, UUID planVersionId, Instant now) {
        // 첫 발행이면 DRAFT → ACTIVE. 이름·설명 수정용 version은 건드리지 않는다.
        jdbc.sql("""
                        UPDATE portfolio
                        SET current_plan_version_id = ?, status = IF(status = 'DRAFT', 'ACTIVE', status),
                            state_generation = state_generation + 1, updated_at = ?
                        WHERE id = ?
                        """)
                .params(bytes(planVersionId), utc(now), bytes(portfolioId))
                .update();
    }

    // --- 배정 ---

    @Override
    public Optional<SlotRow> lockSlot(UUID assetSlotId, UUID ownerUserId) {
        // 슬롯 행만 잠근다(FOR UPDATE OF s). 계좌 행까지 잠그면 거래 입력과 불필요하게 부딪힌다.
        return slot(assetSlotId, ownerUserId, " FOR UPDATE OF s");
    }

    @Override
    public Optional<SlotRow> findSlot(UUID assetSlotId, UUID ownerUserId) {
        return slot(assetSlotId, ownerUserId, "");
    }

    private Optional<SlotRow> slot(UUID assetSlotId, UUID ownerUserId, String lock) {
        return jdbc.sql("""
                        SELECT s.id, s.account_id, a.status AS account_status, a.kind AS account_kind, s.kind, s.instrument_id, s.cash_currency
                        FROM asset_slot s JOIN asset_account a ON a.id = s.account_id
                        WHERE s.id = ? AND s.owner_user_id = ?
                        """ + lock)
                .params(bytes(assetSlotId), bytes(ownerUserId))
                .query(JdbcPortfolioStore::slotRow)
                .optional();
    }

    @Override
    public List<SlotRow> findSlots(Collection<UUID> assetSlotIds, UUID ownerUserId) {
        if (assetSlotIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT s.id, s.account_id, a.status AS account_status, a.kind AS account_kind, s.kind, s.instrument_id, s.cash_currency
                        FROM asset_slot s JOIN asset_account a ON a.id = s.account_id
                        WHERE s.id IN (:slots) AND s.owner_user_id = :owner
                        """)
                .param("slots", assetSlotIds.stream().map(id -> bytes(id)).toList())
                .param("owner", bytes(ownerUserId))
                .query(JdbcPortfolioStore::slotRow)
                .list();
    }

    private static SlotRow slotRow(ResultSet rs, int rowNum) throws SQLException {
        return new SlotRow(
                uuid(rs, "id"),
                uuid(rs, "account_id"),
                "ACTIVE".equals(rs.getString("account_status")),
                AssetAccountKind.valueOf(rs.getString("account_kind")),
                SlotKind.valueOf(rs.getString("kind")),
                uuid(rs, "instrument_id"),
                rs.getString("cash_currency"));
    }

    @Override
    public List<AllocationRow> activeAllocationsOfSlot(UUID assetSlotId) {
        return jdbc.sql("SELECT " + ALLOCATION_COLUMNS
                        + " FROM portfolio_allocation WHERE active_slot_id = ? ORDER BY id FOR UPDATE")
                .param(bytes(assetSlotId))
                .query(JdbcPortfolioStore::allocation)
                .list();
    }

    @Override
    public Set<AssetAccountKind> lockAccountKinds(UUID portfolioId) {
        // 배정 행만 잠근다. 계좌 행을 여기서 잠그면 계좌 → 포트폴리오 잠금 순서가 뒤집힌다.
        return kinds(jdbc.sql("""
                        SELECT c.kind
                        FROM portfolio_allocation a
                        JOIN asset_slot s ON s.id = a.asset_slot_id
                        JOIN asset_account c ON c.id = s.account_id
                        WHERE a.portfolio_id = ? AND a.valid_to IS NULL
                        FOR UPDATE OF a
                        """)
                .param(bytes(portfolioId))
                .query(String.class)
                .list());
    }

    @Override
    public Set<AssetAccountKind> accountKinds(UUID portfolioId) {
        return kinds(jdbc.sql("""
                        SELECT DISTINCT c.kind
                        FROM portfolio p
                        JOIN portfolio_allocation a ON a.portfolio_id = p.id
                        JOIN asset_slot s ON s.id = a.asset_slot_id
                        JOIN asset_account c ON c.id = s.account_id
                        WHERE p.id = ? AND (a.valid_to IS NULL OR (p.status = 'ARCHIVED' AND a.valid_to = (
                            SELECT MAX(last.valid_to) FROM portfolio_allocation last WHERE last.portfolio_id = p.id)))
                        """)
                .param(bytes(portfolioId))
                .query(String.class)
                .list());
    }

    @Override
    public boolean accountSharedRealPortfolio(UUID accountId) {
        return jdbc.sql("""
                        SELECT EXISTS (
                            SELECT 1
                            FROM asset_slot s
                            JOIN portfolio_allocation a ON a.asset_slot_id = s.id
                            JOIN portfolio p ON p.id = a.portfolio_id
                            WHERE s.account_id = ? AND p.held_real_assets)
                        """)
                .param(bytes(accountId))
                .query(Boolean.class)
                .single();
    }

    private static Set<AssetAccountKind> kinds(List<String> rows) {
        Set<AssetAccountKind> result = EnumSet.noneOf(AssetAccountKind.class);
        rows.forEach(row -> result.add(AssetAccountKind.valueOf(row)));
        return result;
    }

    @Override
    public BigDecimal holdingQuantity(UUID assetSlotId) {
        return jdbc.sql("SELECT quantity FROM holding_current WHERE asset_slot_id = ?")
                .param(bytes(assetSlotId))
                .query(BigDecimal.class)
                .optional()
                .orElse(BigDecimal.ZERO);
    }

    @Override
    public BigDecimal lockHoldingQuantity(UUID assetSlotId) {
        return jdbc.sql("SELECT quantity FROM holding_current WHERE asset_slot_id = ? FOR UPDATE")
                .param(bytes(assetSlotId))
                .query(BigDecimal.class)
                .optional()
                .orElse(BigDecimal.ZERO);
    }

    @Override
    public Optional<BigDecimal> holdingAverageCost(UUID assetSlotId) {
        return jdbc.sql("SELECT average_cost FROM holding_current WHERE asset_slot_id = ? AND average_cost IS NOT NULL")
                .param(bytes(assetSlotId))
                .query(BigDecimal.class)
                .optional();
    }

    @Override
    public void updateAllocationCost(UUID allocationId, BigDecimal averageCost) {
        jdbc.sql("UPDATE portfolio_allocation SET average_cost = ? WHERE id = ?")
                .params(averageCost, bytes(allocationId))
                .update();
    }

    @Override
    public void insertAllocation(
            UUID id, UUID ownerUserId, UUID portfolioId, UUID assetSlotId, BigDecimal quantity,
            BigDecimal averageCost, Instant now) {
        jdbc.sql("""
                        INSERT INTO portfolio_allocation (id, created_at, updated_at, version, owner_user_id,
                            portfolio_id, asset_slot_id, quantity, average_cost, valid_from, valid_to)
                        VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, NULL)
                        """)
                .params(bytes(id), utc(now), utc(now), bytes(ownerUserId), bytes(portfolioId), bytes(assetSlotId),
                        quantity, averageCost, utc(now))
                .update();
        // 한 번 실물 자산을 담으면 해제하거나 계좌를 지워도 남는다 (INV-23).
        jdbc.sql("""
                        UPDATE portfolio SET held_real_assets = TRUE
                        WHERE id = ? AND NOT held_real_assets AND EXISTS (
                            SELECT 1 FROM asset_slot s JOIN asset_account c ON c.id = s.account_id
                            WHERE s.id = ? AND c.kind = 'REAL')
                        """)
                .params(bytes(portfolioId), bytes(assetSlotId))
                .update();
    }

    @Override
    public boolean endAllocation(UUID allocationId, int expectedVersion, Instant now) {
        // 시계가 뒤로 가도 valid_to >= valid_from 제약을 어기지 않게 한다.
        return jdbc.sql("""
                        UPDATE portfolio_allocation
                        SET valid_to = GREATEST(?, valid_from), version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ? AND valid_to IS NULL
                        """)
                .params(utc(now), utc(now), bytes(allocationId), expectedVersion)
                .update() == 1;
    }

    @Override
    public Optional<AllocationRow> findAllocation(UUID allocationId, UUID ownerUserId) {
        return jdbc.sql("SELECT " + ALLOCATION_COLUMNS
                        + " FROM portfolio_allocation WHERE id = ? AND owner_user_id = ?")
                .params(bytes(allocationId), bytes(ownerUserId))
                .query(JdbcPortfolioStore::allocation)
                .optional();
    }

    @Override
    public List<AllocationRow> allocations(UUID portfolioId, boolean activeOnly) {
        return jdbc.sql("SELECT " + ALLOCATION_COLUMNS + " FROM portfolio_allocation WHERE portfolio_id = ?"
                        + (activeOnly ? " AND valid_to IS NULL" : "") + " ORDER BY valid_from DESC, id DESC")
                .param(bytes(portfolioId))
                .query(JdbcPortfolioStore::allocation)
                .list();
    }

    @Override
    public int endAllocationsOfPortfolio(UUID portfolioId, Instant now) {
        return jdbc.sql("""
                        UPDATE portfolio_allocation
                        SET valid_to = GREATEST(?, valid_from), version = version + 1, updated_at = ?
                        WHERE portfolio_id = ? AND valid_to IS NULL
                        """)
                .params(utc(now), utc(now), bytes(portfolioId))
                .update();
    }

    @Override
    public Set<UUID> endAllocationsOfAccount(UUID accountId, Instant now) {
        Set<UUID> affected = ids(jdbc.sql("""
                        SELECT DISTINCT a.portfolio_id
                        FROM portfolio_allocation a JOIN asset_slot s ON s.id = a.asset_slot_id
                        WHERE s.account_id = ? AND a.valid_to IS NULL
                        """)
                .param(bytes(accountId))
                .query(byte[].class)
                .list());
        if (!affected.isEmpty()) {
            jdbc.sql("""
                            UPDATE portfolio_allocation a JOIN asset_slot s ON s.id = a.asset_slot_id
                            SET a.valid_to = GREATEST(?, a.valid_from), a.version = a.version + 1, a.updated_at = ?
                            WHERE s.account_id = ? AND a.valid_to IS NULL
                            """)
                    .params(utc(now), utc(now), bytes(accountId))
                    .update();
        }
        return affected;
    }

    @Override
    public void lockReportsOf(UUID portfolioId) {
        jdbc.sql("SELECT id FROM portfolio_report WHERE portfolio_id = ? ORDER BY id FOR UPDATE")
                .param(bytes(portfolioId))
                .query(byte[].class)
                .list();
    }

    @Override
    public List<String> bodyObjectKeysOf(UUID portfolioId) {
        return jdbc.sql("""
                        SELECT body_object_key FROM portfolio_plan_version WHERE portfolio_id = :id
                        UNION ALL
                        SELECT v.body_object_key FROM portfolio_report_revision v
                        JOIN portfolio_report r ON r.id = v.report_id WHERE r.portfolio_id = :id
                        """)
                .param("id", bytes(portfolioId))
                .query(String.class)
                .list();
    }

    @Override
    public void deletePortfolio(UUID portfolioId) {
        // 서로 가리키는 포인터를 먼저 끊고, 자식부터 지운다.
        for (String statement : List.of(
                "UPDATE portfolio SET current_plan_version_id = NULL, current_snapshot_id = NULL WHERE id = ?",
                "UPDATE portfolio_review SET correction_of_review_id = NULL WHERE portfolio_id = ?",
                "DELETE FROM portfolio_review WHERE portfolio_id = ?",
                "DELETE c FROM valuation_input_reference c JOIN portfolio_snapshot s ON s.id = c.snapshot_id"
                        + " WHERE s.portfolio_id = ?",
                "DELETE c FROM portfolio_snapshot_item c JOIN portfolio_snapshot s ON s.id = c.snapshot_id"
                        + " WHERE s.portfolio_id = ?",
                "DELETE FROM portfolio_snapshot WHERE portfolio_id = ?",
                "DELETE c FROM portfolio_report_tag c JOIN portfolio_report r ON r.id = c.report_id"
                        + " WHERE r.portfolio_id = ?",
                "DELETE c FROM portfolio_report_instrument c JOIN portfolio_report r ON r.id = c.report_id"
                        + " WHERE r.portfolio_id = ?",
                "DELETE c FROM portfolio_report_draft c JOIN portfolio_report r ON r.id = c.report_id"
                        + " WHERE r.portfolio_id = ?",
                "DELETE c FROM portfolio_report_revision c JOIN portfolio_report r ON r.id = c.report_id"
                        + " WHERE r.portfolio_id = ?",
                "DELETE FROM portfolio_report WHERE portfolio_id = ?",
                "DELETE FROM portfolio_allocation WHERE portfolio_id = ?",
                "DELETE FROM portfolio_plan_draft WHERE portfolio_id = ?",
                "DELETE c FROM portfolio_target c JOIN portfolio_plan_version v ON v.id = c.plan_version_id"
                        + " WHERE v.portfolio_id = ?",
                "DELETE FROM portfolio_plan_version WHERE portfolio_id = ?",
                "DELETE FROM portfolio WHERE id = ?")) {
            jdbc.sql(statement).param(bytes(portfolioId)).update();
        }
    }

    @Override
    public void deleteAllocationsOfAccount(UUID accountId) {
        jdbc.sql("""
                        DELETE a FROM portfolio_allocation a JOIN asset_slot s ON s.id = a.asset_slot_id
                        WHERE s.account_id = ?
                        """)
                .param(bytes(accountId))
                .update();
    }

    @Override
    public Set<UUID> portfoliosHoldingSlots(Collection<UUID> assetSlotIds) {
        if (assetSlotIds.isEmpty()) {
            return Set.of();
        }
        return ids(jdbc.sql("SELECT DISTINCT portfolio_id FROM portfolio_allocation WHERE active_slot_id IN (:slots)")
                .param("slots", bytes(assetSlotIds))
                .query(byte[].class)
                .list());
    }

    @Override
    public Set<UUID> activePortfolioIdsOf(UUID ownerUserId) {
        return ids(jdbc.sql("SELECT id FROM portfolio WHERE owner_user_id = ? AND status <> 'ARCHIVED'")
                .param(bytes(ownerUserId))
                .query(byte[].class)
                .list());
    }

    @Override
    public Set<UUID> portfoliosAffectedBy(Collection<UUID> instrumentIds, Collection<String> currencies) {
        if (instrumentIds.isEmpty() && currencies.isEmpty()) {
            return Set.of();
        }
        // IN ()은 문법 오류라 빈 쪽에는 맞는 값이 없는 자리표시를 넣는다.
        List<byte[]> instruments = instrumentIds.isEmpty() ? List.of(new byte[16]) : bytes(instrumentIds);
        List<String> codes = currencies.isEmpty() ? List.of("---") : List.copyOf(currencies);
        return ids(jdbc.sql("""
                        SELECT DISTINCT p.id
                        FROM portfolio p
                        JOIN portfolio_allocation a ON a.portfolio_id = p.id AND a.valid_to IS NULL
                        JOIN asset_slot s ON s.id = a.asset_slot_id
                        LEFT JOIN instrument i ON i.id = s.instrument_id
                        WHERE p.status <> 'ARCHIVED'
                          AND (s.instrument_id IN (:instruments) OR COALESCE(i.currency, s.cash_currency) IN (:codes))
                        """)
                .param("instruments", instruments)
                .param("codes", codes)
                .query(byte[].class)
                .list());
    }

    @Override
    public List<SlotAllocation> activeAllocationsOfOwner(UUID ownerUserId) {
        return jdbc.sql("""
                        SELECT a.asset_slot_id, a.id, a.portfolio_id, p.name, a.quantity
                        FROM portfolio_allocation a JOIN portfolio p ON p.id = a.portfolio_id
                        WHERE a.owner_user_id = ? AND a.valid_to IS NULL
                        ORDER BY p.name, a.id
                        """)
                .param(bytes(ownerUserId))
                .query((rs, rowNum) -> new SlotAllocation(
                        uuid(rs, "asset_slot_id"), uuid(rs, "id"), uuid(rs, "portfolio_id"), rs.getString("name"),
                        rs.getBigDecimal("quantity")))
                .list();
    }

    @Override
    public Set<UUID> targetInstrumentIds(UUID ownerUserId, UUID portfolioId) {
        // 현재 계획의 목표 종목. 보유하지 않아도 시세를 받는다(목표만 있는 항목 표시).
        StringBuilder sql = new StringBuilder("""
                SELECT DISTINCT t.instrument_id
                FROM portfolio p JOIN portfolio_target t ON t.plan_version_id = p.current_plan_version_id
                WHERE p.status <> 'ARCHIVED' AND t.instrument_id IS NOT NULL
                """);
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (ownerUserId != null) {
            sql.append(" AND p.owner_user_id = ?");
            params.add(bytes(ownerUserId));
        }
        if (portfolioId != null) {
            sql.append(" AND p.id = ?");
            params.add(bytes(portfolioId));
        }
        return ids(jdbc.sql(sql.toString()).params(params).query(byte[].class).list());
    }

    // --- 계획 ---

    @Override
    public Optional<DraftRow> findDraft(UUID portfolioId) {
        return jdbc.sql("SELECT " + DRAFT_COLUMNS + " FROM portfolio_plan_draft WHERE portfolio_id = ?")
                .param(bytes(portfolioId))
                .query(JdbcPortfolioStore::draft)
                .optional();
    }

    @Override
    public Optional<DraftRow> lockDraft(UUID portfolioId) {
        return jdbc.sql("SELECT " + DRAFT_COLUMNS + " FROM portfolio_plan_draft WHERE portfolio_id = ? FOR UPDATE")
                .param(bytes(portfolioId))
                .query(JdbcPortfolioStore::draft)
                .optional();
    }

    @Override
    public void insertDraft(DraftRow draft) {
        jdbc.sql("""
                        INSERT INTO portfolio_plan_draft (portfolio_id, base_plan_version_id, targets_json,
                            report_title, report_summary, thesis_markdown, change_reason, default_tolerance_pp,
                            ai_written, version, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(draft.portfolioId()), bytes(draft.basePlanVersionId()), draft.targetsJson(),
                        draft.reportTitle(), draft.reportSummary(), draft.thesisMarkdown(), draft.changeReason(),
                        draft.defaultTolerancePp(), draft.aiWritten(), draft.version(), utc(draft.updatedAt()))
                .update();
    }

    @Override
    public boolean updateDraft(DraftRow draft, int expectedVersion) {
        return jdbc.sql("""
                        UPDATE portfolio_plan_draft
                        SET base_plan_version_id = ?, targets_json = ?, report_title = ?, report_summary = ?,
                            thesis_markdown = ?, change_reason = ?, default_tolerance_pp = ?, ai_written = ?, version = version + 1,
                            updated_at = ?
                        WHERE portfolio_id = ? AND version = ?
                        """)
                .params(bytes(draft.basePlanVersionId()), draft.targetsJson(), draft.reportTitle(),
                        draft.reportSummary(), draft.thesisMarkdown(), draft.changeReason(),
                        draft.defaultTolerancePp(), draft.aiWritten(), utc(draft.updatedAt()), bytes(draft.portfolioId()),
                        expectedVersion)
                .update() == 1;
    }

    @Override
    public int nextPlanVersionNo(UUID portfolioId) {
        return jdbc.sql("SELECT COALESCE(MAX(version_no), 0) + 1 FROM portfolio_plan_version WHERE portfolio_id = ?")
                .param(bytes(portfolioId))
                .query(Integer.class)
                .single();
    }

    @Override
    public void insertPlanVersion(PlanVersionRow plan, List<Target> targets) {
        jdbc.sql("""
                        INSERT INTO portfolio_plan_version (id, portfolio_id, version_no, effective_from,
                            default_tolerance_pp, report_title, report_summary, body_object_key, body_sha256,
                            body_chars, outline_json, reading_minutes, change_reason, created_by, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(plan.id()), bytes(plan.portfolioId()), plan.versionNo(), utc(plan.effectiveFrom()),
                        plan.defaultTolerancePp(), plan.reportTitle(), plan.reportSummary(), plan.bodyObjectKey(),
                        plan.bodySha256(), plan.bodyChars(), plan.outlineJson(), plan.readingMinutes(),
                        plan.changeReason(), bytes(plan.createdBy()), utc(plan.effectiveFrom()))
                .update();
        for (Target target : targets) {
            // 항목별 허용폭이 없으면 그 버전의 기본값을 그대로 적어 둔다(버전은 불변이라 나중에 달라지지 않는다).
            jdbc.sql("""
                            INSERT INTO portfolio_target (plan_version_id, kind, instrument_id, cash_currency,
                                target_weight_pct, tolerance_pp)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)
                    .params(bytes(plan.id()), target.key().kind().name(), bytes(target.key().instrumentId()),
                            target.key().currency(), target.weightPct(),
                            target.tolerancePp() == null ? plan.defaultTolerancePp() : target.tolerancePp())
                    .update();
        }
    }

    @Override
    public List<PlanVersionRow> listPlanVersions(UUID portfolioId) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS
                        + " FROM portfolio_plan_version WHERE portfolio_id = ? ORDER BY version_no DESC")
                .param(bytes(portfolioId))
                .query(JdbcPortfolioStore::plan)
                .list();
    }

    @Override
    public Optional<PlanVersionRow> findPlanVersion(UUID portfolioId, int versionNo) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS
                        + " FROM portfolio_plan_version WHERE portfolio_id = ? AND version_no = ?")
                .params(bytes(portfolioId), versionNo)
                .query(JdbcPortfolioStore::plan)
                .optional();
    }

    @Override
    public Optional<PlanVersionRow> findPlanVersionById(UUID planVersionId) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS + " FROM portfolio_plan_version WHERE id = ?")
                .param(bytes(planVersionId))
                .query(JdbcPortfolioStore::plan)
                .optional();
    }

    @Override
    public List<Target> targetsOf(UUID planVersionId) {
        return jdbc.sql("""
                        SELECT kind, instrument_id, cash_currency, target_weight_pct, tolerance_pp
                        FROM portfolio_target WHERE plan_version_id = ? ORDER BY target_key
                        """)
                .param(bytes(planVersionId))
                .query((rs, rowNum) -> new Target(
                        "SECURITY".equals(rs.getString("kind"))
                                ? TargetKey.security(uuid(rs, "instrument_id"))
                                : TargetKey.cash(rs.getString("cash_currency")),
                        rs.getBigDecimal("target_weight_pct"),
                        rs.getBigDecimal("tolerance_pp")))
                .list();
    }

    @Override
    public Optional<PlanVersionRow> planEffectiveAt(UUID portfolioId, Instant at) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS + """
                         FROM portfolio_plan_version WHERE portfolio_id = ? AND effective_from <= ?
                        ORDER BY version_no DESC LIMIT 1
                        """)
                .params(bytes(portfolioId), utc(at))
                .query(JdbcPortfolioStore::plan)
                .optional();
    }

    // --- 점검 ---

    @Override
    public void insertReview(ReviewRow review, UUID createdBy) {
        jdbc.sql("""
                        INSERT INTO portfolio_review (id, portfolio_id, plan_version_id, reviewed_at, decision,
                            supporting_md, opposing_md, next_check_at, correction_of_review_id, created_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(review.id()), bytes(review.portfolioId()), bytes(review.planVersionId()),
                        utc(review.reviewedAt()), review.decision(), review.supportingMarkdown(),
                        review.opposingMarkdown(), utc(review.nextCheckAt()), bytes(review.correctionOfReviewId()),
                        bytes(createdBy))
                .update();
    }

    @Override
    public List<ReviewRow> listReviews(UUID portfolioId) {
        return jdbc.sql(REVIEW_SELECT + " WHERE r.portfolio_id = ? ORDER BY r.reviewed_at DESC, r.id DESC")
                .param(bytes(portfolioId))
                .query(JdbcPortfolioStore::review)
                .list();
    }

    @Override
    public Optional<ReviewRow> findReview(UUID reviewId, UUID portfolioId) {
        return jdbc.sql(REVIEW_SELECT + " WHERE r.id = ? AND r.portfolio_id = ?")
                .params(bytes(reviewId), bytes(portfolioId))
                .query(JdbcPortfolioStore::review)
                .optional();
    }

    // --- 변환 ---

    private static Set<UUID> ids(List<byte[]> rows) {
        Set<UUID> result = new LinkedHashSet<>();
        rows.forEach(row -> result.add(UuidV7.fromBytes(row)));
        return result;
    }

    private static PortfolioRow portfolio(ResultSet rs, int rowNum) throws SQLException {
        return new PortfolioRow(
                uuid(rs, "id"),
                uuid(rs, "owner_user_id"),
                rs.getString("name"),
                rs.getString("description"),
                PortfolioStatus.valueOf(rs.getString("status")),
                uuid(rs, "current_plan_version_id"),
                uuid(rs, "current_snapshot_id"),
                rs.getLong("state_generation"),
                rs.getBoolean("held_real_assets"),
                rs.getInt("version"),
                instant(rs, "created_at"));
    }

    private static AllocationRow allocation(ResultSet rs, int rowNum) throws SQLException {
        return new AllocationRow(
                uuid(rs, "id"),
                uuid(rs, "portfolio_id"),
                uuid(rs, "asset_slot_id"),
                rs.getBigDecimal("quantity"),
                rs.getBigDecimal("average_cost"),
                instant(rs, "valid_from"),
                instant(rs, "valid_to"),
                rs.getInt("version"));
    }

    private static DraftRow draft(ResultSet rs, int rowNum) throws SQLException {
        return new DraftRow(
                uuid(rs, "portfolio_id"),
                uuid(rs, "base_plan_version_id"),
                rs.getString("targets_json"),
                rs.getString("report_title"),
                rs.getString("report_summary"),
                rs.getString("thesis_markdown"),
                rs.getString("change_reason"),
                rs.getBigDecimal("default_tolerance_pp"),
                rs.getBoolean("ai_written"),
                rs.getInt("version"),
                instant(rs, "updated_at"));
    }

    private static PlanVersionRow plan(ResultSet rs, int rowNum) throws SQLException {
        return new PlanVersionRow(
                uuid(rs, "id"),
                uuid(rs, "portfolio_id"),
                rs.getInt("version_no"),
                instant(rs, "effective_from"),
                rs.getBigDecimal("default_tolerance_pp"),
                rs.getString("report_title"),
                rs.getString("report_summary"),
                rs.getString("body_object_key"),
                rs.getString("body_sha256"),
                rs.getInt("body_chars"),
                rs.getString("outline_json"),
                rs.getInt("reading_minutes"),
                rs.getString("change_reason"),
                uuid(rs, "created_by"));
    }

    private static ReviewRow review(ResultSet rs, int rowNum) throws SQLException {
        return new ReviewRow(
                uuid(rs, "id"),
                uuid(rs, "portfolio_id"),
                uuid(rs, "plan_version_id"),
                rs.getInt("version_no"),
                instant(rs, "reviewed_at"),
                rs.getString("decision"),
                rs.getString("supporting_md"),
                rs.getString("opposing_md"),
                instant(rs, "next_check_at"),
                uuid(rs, "correction_of_review_id"));
    }
}
