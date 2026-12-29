package com.kharmine.common.persistence.report;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.report.ReportStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link ReportStore}의 명시적 SQL 구현. 소유자 조건 없이 찾는 것은 공개 리포트({@code SHARED_SELECT})뿐이고, 삭제된 리포트는 빠진다. */
@Repository
class JdbcReportStore implements ReportStore {

    private static final String REPORT_SELECT = """
            SELECT r.id, r.portfolio_id, p.name AS portfolio_name, (p.status = 'ARCHIVED') AS portfolio_archived,
                   r.owner_user_id, r.status, r.visibility, r.hidden_by_operator, r.latest_revision_no, r.latest_title, r.latest_summary,
                   r.latest_published_at, pv.version_no AS plan_version_no, r.sort_title, r.has_unpublished_draft,
                   r.version, r.created_at, r.updated_at
            FROM portfolio_report r
            JOIN portfolio p ON p.id = r.portfolio_id
            LEFT JOIN portfolio_report_revision rv ON rv.report_id = r.id AND rv.revision_no = r.latest_revision_no
            LEFT JOIN portfolio_plan_version pv ON pv.id = rv.plan_version_id
            """;

    /** 남에게 보이는 조건은 여기 한 곳에만 둔다. 목록과 뷰어가 같은 조건을 쓴다. */
    private static final String SHARED_SELECT = """
            SELECT r.id, r.portfolio_id, p.name AS portfolio_name, FALSE AS portfolio_archived,
                   r.owner_user_id, r.status, r.visibility, r.hidden_by_operator, r.latest_revision_no, r.latest_title, r.latest_summary,
                   r.latest_published_at, NULL AS plan_version_no, r.sort_title, r.has_unpublished_draft,
                   r.version, r.created_at, r.updated_at, pp.id AS author_profile_id, pp.nickname AS author_nickname
            FROM portfolio_report r
            JOIN portfolio p ON p.id = r.portfolio_id
            JOIN app_user u ON u.id = r.owner_user_id
            JOIN public_profile pp ON pp.user_id = r.owner_user_id
            WHERE r.visibility = 'PUBLIC' AND NOT r.hidden_by_operator AND r.status = 'ACTIVE' AND r.latest_revision_no IS NOT NULL
              AND p.status <> 'ARCHIVED' AND u.account_status = 'ACTIVE'
              AND NOT EXISTS (SELECT 1 FROM user_block b
                              WHERE b.blocker_user_id = :viewer AND b.blocked_user_id = r.owner_user_id)
            """;

    private static final String REVISION_SELECT = """
            SELECT v.id, v.report_id, v.revision_no, v.report_title, v.report_summary, v.body_object_key,
                   v.body_sha256, v.body_chars, CAST(v.outline_json AS CHAR) AS outline_json, v.reading_minutes,
                   v.plan_version_id, pv.version_no AS plan_version_no, v.created_at
            FROM portfolio_report_revision v
            LEFT JOIN portfolio_plan_version pv ON pv.id = v.plan_version_id
            """;

    private static final String DRAFT_COLUMNS =
            "report_id, base_revision_no, report_title, report_summary, body_markdown, ai_written, version, updated_at";

    private final JdbcClient jdbc;

    JdbcReportStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // --- 리포트 ---

    @Override
    public int countNotDeleted(UUID portfolioId) {
        return jdbc.sql("SELECT COUNT(*) FROM portfolio_report WHERE portfolio_id = ? AND status <> 'DELETED'")
                .param(bytes(portfolioId))
                .query(Integer.class)
                .single();
    }

    @Override
    public void insertReport(UUID id, UUID portfolioId, UUID ownerUserId, String sortTitle, Instant now) {
        jdbc.sql("""
                        INSERT INTO portfolio_report (id, created_at, updated_at, version, portfolio_id,
                            owner_user_id, status, sort_title, has_unpublished_draft)
                        VALUES (?, ?, ?, 0, ?, ?, 'ACTIVE', ?, TRUE)
                        """)
                .params(bytes(id), utc(now), utc(now), bytes(portfolioId), bytes(ownerUserId), sortTitle)
                .update();
    }

    @Override
    public Optional<ReportRow> findReport(UUID reportId, UUID ownerUserId) {
        return jdbc.sql(REPORT_SELECT + " WHERE r.id = ? AND r.owner_user_id = ? AND r.status <> 'DELETED'")
                .params(bytes(reportId), bytes(ownerUserId))
                .query(JdbcReportStore::report)
                .optional();
    }

    @Override
    public Optional<ReportRow> lockReport(UUID reportId, UUID ownerUserId) {
        return jdbc.sql(REPORT_SELECT
                        + " WHERE r.id = ? AND r.owner_user_id = ? AND r.status <> 'DELETED' FOR UPDATE OF r")
                .params(bytes(reportId), bytes(ownerUserId))
                .query(JdbcReportStore::report)
                .optional();
    }

    @Override
    public boolean updateState(
            UUID reportId, ReportStatus status, Visibility visibility, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE portfolio_report SET status = ?, visibility = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ? AND status <> 'DELETED'
                        """)
                .params(status.name(), visibility.name(), utc(now), bytes(reportId), expectedVersion)
                .update() == 1;
    }

    @Override
    public void markDeleted(UUID reportId, Instant now) {
        jdbc.sql("""
                        UPDATE portfolio_report
                        SET status = 'DELETED', visibility = 'PRIVATE', deleted_at = ?, version = version + 1, updated_at = ?
                        WHERE id = ?
                        """)
                .params(utc(now), utc(now), bytes(reportId))
                .update();
    }

    @Override
    public void draftSaved(UUID reportId, String draftTitle, Instant now) {
        // 리포트의 version(보관·태그 변경용 ETag)은 올리지 않는다. 초안은 초안의 버전으로 따로 보호한다.
        jdbc.sql("""
                        UPDATE portfolio_report
                        SET has_unpublished_draft = TRUE,
                            sort_title = IF(latest_revision_no IS NULL, ?, sort_title), updated_at = ?
                        WHERE id = ?
                        """)
                .params(draftTitle == null ? "" : draftTitle, utc(now), bytes(reportId))
                .update();
    }

    @Override
    public void published(UUID reportId, int revisionNo, String title, String summary, Instant now) {
        jdbc.sql("""
                        UPDATE portfolio_report
                        SET latest_revision_no = ?, latest_title = ?, latest_summary = ?, latest_published_at = ?,
                            sort_title = ?, has_unpublished_draft = FALSE, updated_at = ?
                        WHERE id = ?
                        """)
                .params(revisionNo, title, summary, utc(now), title, utc(now), bytes(reportId))
                .update();
    }

    @Override
    public List<ReportRow> list(ListQuery query, Position from, boolean backwards, int limit) {
        if (query.portfolioIds() != null && query.portfolioIds().isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(REPORT_SELECT).append(" WHERE r.owner_user_id = :owner AND r.status = :status");
        Map<String, Object> params = new HashMap<>();
        params.put("owner", bytes(query.ownerUserId()));
        params.put("status", query.status().name());
        if (query.portfolioIds() != null) {
            sql.append(" AND r.portfolio_id IN (:portfolios)");
            params.put("portfolios", bytes(query.portfolioIds()));
        }
        if (query.tagIds() != null && !query.tagIds().isEmpty()) {
            List<UUID> tags = new ArrayList<>(new LinkedHashSet<>(query.tagIds()));
            params.put("tags", bytes(tags));
            if (query.tagMatch() == TagMatch.ANY) {
                sql.append("""
                         AND EXISTS (SELECT 1 FROM portfolio_report_tag l
                                     WHERE l.report_id = r.id AND l.owner_user_id = :owner AND l.tag_id IN (:tags))
                        """);
            } else {
                // 모두 포함: 연결 행은 (리포트, 태그)마다 하나라서 개수가 같으면 전부 붙어 있는 것이다.
                sql.append("""
                         AND r.id IN (SELECT l.report_id FROM portfolio_report_tag l
                                      WHERE l.owner_user_id = :owner AND l.tag_id IN (:tags)
                                      GROUP BY l.report_id HAVING COUNT(*) = :tagCount)
                        """);
                params.put("tagCount", tags.size());
            }
        }
        if (query.instrumentId() != null) {
            sql.append("""
                     AND EXISTS (SELECT 1 FROM portfolio_report_instrument i
                                 WHERE i.report_id = r.id AND i.instrument_id = :instrument)
                    """);
            params.put("instrument", bytes(query.instrumentId()));
        }

        return page(sql, params, query.sort(), from, backwards, limit, JdbcReportStore::report);
    }

    @Override
    public List<SharedRow> listShared(SharedQuery query, Position from, boolean backwards, int limit) {
        StringBuilder sql = new StringBuilder(SHARED_SELECT);
        Map<String, Object> params = new HashMap<>();
        params.put("viewer", bytes(query.viewerUserId()));
        if (query.title() != null) {
            sql.append(" AND (p.name LIKE :title OR r.latest_title LIKE :title)");
            params.put("title", contains(query.title()));
        }
        if (query.normalizedTag() != null) {
            sql.append("""
                     AND EXISTS (SELECT 1 FROM portfolio_report_tag l JOIN report_tag t ON t.id = l.tag_id
                                 WHERE l.report_id = r.id AND t.normalized_name LIKE :tag)
                    """);
            params.put("tag", contains(query.normalizedTag()));
        }
        if (query.instrumentId() != null) {
            sql.append("""
                     AND EXISTS (SELECT 1 FROM portfolio_report_instrument i
                                 WHERE i.report_id = r.id AND i.instrument_id = :instrument)
                    """);
            params.put("instrument", bytes(query.instrumentId()));
        }
        return page(sql, params, query.sort(), from, backwards, limit, JdbcReportStore::shared);
    }

    @Override
    public Optional<SharedRow> findShared(UUID reportId, UUID viewerUserId) {
        return jdbc.sql(SHARED_SELECT + " AND r.id = :id")
                .param("viewer", bytes(viewerUserId))
                .param("id", bytes(reportId))
                .query(JdbcReportStore::shared)
                .optional();
    }

    @Override
    public List<TagCount> sharedTags(UUID viewerUserId, String normalizedText, int limit) {
        return jdbc.sql("SELECT MIN(t.display_name) AS name, COUNT(*) AS report_count FROM (" + SHARED_SELECT + """
                        ) s
                        JOIN portfolio_report_tag l ON l.report_id = s.id
                        JOIN report_tag t ON t.id = l.tag_id
                        WHERE t.normalized_name LIKE :text
                        GROUP BY t.normalized_name ORDER BY report_count DESC, t.normalized_name LIMIT :limit
                        """)
                .param("viewer", bytes(viewerUserId))
                .param("text", contains(normalizedText == null ? "" : normalizedText))
                .param("limit", limit)
                .query((rs, n) -> new TagCount(rs.getString("name"), rs.getInt("report_count")))
                .list();
    }

    /** LIKE 특수문자는 글자 그대로 찾는다. */
    private static String contains(String text) {
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    /** 조건까지 붙인 SQL에 keyset 위치·정렬·개수를 붙여 한 쪽을 읽는다. 결과는 항상 정렬 순서대로다. */
    private <T> List<T> page(
            StringBuilder sql, Map<String, Object> params, Sort sort, Position from, boolean backwards, int limit,
            RowMapper<T> mapper) {
        boolean titleSort = sort == Sort.TITLE_ASC;
        String column = switch (sort) {
            case PUBLISHED_DESC -> "r.published_sort_at";
            case UPDATED_DESC -> "r.updated_at";
            case TITLE_ASC -> "r.sort_title";
        };
        // 정렬이 오름차순이면 다음 쪽은 '>', 내림차순이면 '<'. 이전 쪽은 그 반대로 읽은 뒤 뒤집는다.
        boolean ascending = titleSort != backwards;
        if (from != null) {
            sql.append(" AND (").append(column).append(", r.id) ").append(ascending ? ">" : "<").append(" (:key, :id)");
            params.put("key", titleSort ? from.title() : utc(from.time()));
            params.put("id", bytes(from.id()));
        }
        String direction = ascending ? "ASC" : "DESC";
        sql.append(" ORDER BY ").append(column).append(' ').append(direction).append(", r.id ").append(direction)
                .append(" LIMIT :limit");
        params.put("limit", limit);

        List<T> rows = new ArrayList<>(jdbc.sql(sql.toString()).params(params).query(mapper).list());
        if (backwards) {
            Collections.reverse(rows);
        }
        return rows;
    }

    // --- 초안 ---

    @Override
    public void insertDraft(DraftRow draft) {
        jdbc.sql("""
                        INSERT INTO portfolio_report_draft (report_id, base_revision_no, report_title, report_summary,
                            body_markdown, ai_written, version, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(draft.reportId()), draft.baseRevisionNo(), draft.title(), draft.summary(),
                        draft.bodyMarkdown(), draft.aiWritten(), draft.version(), utc(draft.updatedAt()))
                .update();
    }

    @Override
    public Optional<DraftRow> findDraft(UUID reportId) {
        return jdbc.sql("SELECT " + DRAFT_COLUMNS + " FROM portfolio_report_draft WHERE report_id = ?")
                .param(bytes(reportId))
                .query(JdbcReportStore::draft)
                .optional();
    }

    @Override
    public Optional<DraftRow> lockDraft(UUID reportId) {
        return jdbc.sql("SELECT " + DRAFT_COLUMNS + " FROM portfolio_report_draft WHERE report_id = ? FOR UPDATE")
                .param(bytes(reportId))
                .query(JdbcReportStore::draft)
                .optional();
    }

    @Override
    public boolean updateDraft(DraftRow draft, int expectedVersion) {
        return jdbc.sql("""
                        UPDATE portfolio_report_draft
                        SET base_revision_no = ?, report_title = ?, report_summary = ?, body_markdown = ?, ai_written = ?,
                            version = version + 1, updated_at = ?
                        WHERE report_id = ? AND version = ?
                        """)
                .params(draft.baseRevisionNo(), draft.title(), draft.summary(), draft.bodyMarkdown(),
                        draft.aiWritten(), utc(draft.updatedAt()), bytes(draft.reportId()), expectedVersion)
                .update() == 1;
    }

    // --- 리비전 ---

    @Override
    public void insertRevision(RevisionRow revision, UUID createdBy) {
        jdbc.sql("""
                        INSERT INTO portfolio_report_revision (id, report_id, revision_no, report_title,
                            report_summary, body_object_key, body_sha256, body_chars, outline_json, reading_minutes,
                            plan_version_id, created_by, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(revision.id()), bytes(revision.reportId()), revision.revisionNo(), revision.title(),
                        revision.summary(), revision.bodyObjectKey(), revision.bodySha256(), revision.bodyChars(),
                        revision.outlineJson(), revision.readingMinutes(), bytes(revision.planVersionId()),
                        bytes(createdBy), utc(revision.createdAt()))
                .update();
    }

    @Override
    public Optional<RevisionRow> findRevision(UUID reportId, int revisionNo) {
        return jdbc.sql(REVISION_SELECT + " WHERE v.report_id = ? AND v.revision_no = ?")
                .params(bytes(reportId), revisionNo)
                .query(JdbcReportStore::revision)
                .optional();
    }

    @Override
    public List<RevisionRow> listRevisions(UUID reportId, Integer beforeRevisionNo, int limit) {
        return jdbc.sql(REVISION_SELECT + " WHERE v.report_id = ? AND v.revision_no < ? "
                        + "ORDER BY v.revision_no DESC LIMIT ?")
                .params(bytes(reportId), beforeRevisionNo == null ? Integer.MAX_VALUE : beforeRevisionNo, limit)
                .query(JdbcReportStore::revision)
                .list();
    }

    @Override
    public List<String> objectKeysOf(UUID reportId) {
        return jdbc.sql("SELECT body_object_key FROM portfolio_report_revision WHERE report_id = ?")
                .param(bytes(reportId))
                .query(String.class)
                .list();
    }

    // --- 관련 종목 ---

    @Override
    public void replaceInstruments(UUID reportId, Collection<UUID> instrumentIds) {
        jdbc.sql("DELETE FROM portfolio_report_instrument WHERE report_id = ?").param(bytes(reportId)).update();
        for (UUID instrumentId : instrumentIds) {
            jdbc.sql("INSERT INTO portfolio_report_instrument (report_id, instrument_id) VALUES (?, ?)")
                    .params(bytes(reportId), bytes(instrumentId))
                    .update();
        }
    }

    @Override
    public Map<UUID, List<InstrumentRef>> instrumentsOf(Collection<UUID> reportIds) {
        Map<UUID, List<InstrumentRef>> result = new HashMap<>();
        if (reportIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT l.report_id, i.id, i.symbol, i.name, i.venue_mic
                        FROM portfolio_report_instrument l JOIN instrument i ON i.id = l.instrument_id
                        WHERE l.report_id IN (:ids) ORDER BY i.venue_mic, i.symbol
                        """)
                .param("ids", bytes(reportIds))
                .query(rs -> {
                    result.computeIfAbsent(uuid(rs, "report_id"), key -> new ArrayList<>())
                            .add(new InstrumentRef(
                                    uuid(rs, "id"), rs.getString("symbol"), rs.getString("name"),
                                    rs.getString("venue_mic")));
                });
        return result;
    }

    // --- 태그 ---

    @Override
    public int countTags(UUID ownerUserId) {
        return jdbc.sql("SELECT COUNT(*) FROM report_tag WHERE owner_user_id = ?")
                .param(bytes(ownerUserId))
                .query(Integer.class)
                .single();
    }

    @Override
    public Optional<TagRow> findTagByName(UUID ownerUserId, String normalizedName) {
        return jdbc.sql("""
                        SELECT id, display_name, normalized_name, version, 0 AS report_count
                        FROM report_tag WHERE owner_user_id = ? AND normalized_name = ?
                        """)
                .params(bytes(ownerUserId), normalizedName)
                .query(JdbcReportStore::tag)
                .optional();
    }

    @Override
    public Optional<TagRow> findTag(UUID tagId, UUID ownerUserId) {
        return tag(tagId, ownerUserId, "");
    }

    @Override
    public Optional<TagRow> lockTag(UUID tagId, UUID ownerUserId) {
        return tag(tagId, ownerUserId, " FOR UPDATE");
    }

    private Optional<TagRow> tag(UUID tagId, UUID ownerUserId, String lock) {
        return jdbc.sql("""
                        SELECT id, display_name, normalized_name, version, 0 AS report_count
                        FROM report_tag WHERE id = ? AND owner_user_id = ?
                        """ + lock)
                .params(bytes(tagId), bytes(ownerUserId))
                .query(JdbcReportStore::tag)
                .optional();
    }

    @Override
    public void insertTag(UUID id, UUID ownerUserId, String displayName, String normalizedName, Instant now) {
        jdbc.sql("""
                        INSERT INTO report_tag (id, owner_user_id, display_name, normalized_name, created_at,
                            updated_at, version)
                        VALUES (?, ?, ?, ?, ?, ?, 0)
                        """)
                .params(bytes(id), bytes(ownerUserId), displayName, normalizedName, utc(now), utc(now))
                .update();
    }

    @Override
    public boolean renameTag(UUID tagId, String displayName, String normalizedName, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE report_tag SET display_name = ?, normalized_name = ?, version = version + 1,
                            updated_at = ?
                        WHERE id = ? AND version = ?
                        """)
                .params(displayName, normalizedName, utc(now), bytes(tagId), expectedVersion)
                .update() == 1;
    }

    @Override
    public void deleteTag(UUID tagId) {
        jdbc.sql("DELETE FROM portfolio_report_tag WHERE tag_id = ?").param(bytes(tagId)).update();
        jdbc.sql("DELETE FROM report_tag WHERE id = ?").param(bytes(tagId)).update();
    }

    @Override
    public List<TagRow> listTags(UUID ownerUserId, String normalizedPrefix) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id, t.display_name, t.normalized_name, t.version,
                       (SELECT COUNT(*) FROM portfolio_report_tag l WHERE l.tag_id = t.id) AS report_count
                FROM report_tag t WHERE t.owner_user_id = ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(bytes(ownerUserId));
        if (normalizedPrefix != null && !normalizedPrefix.isEmpty()) {
            // LIKE 특수문자는 글자 그대로 찾는다.
            sql.append(" AND t.normalized_name LIKE ?");
            params.add(normalizedPrefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        sql.append(" ORDER BY report_count DESC, t.normalized_name");
        return jdbc.sql(sql.toString()).params(params).query(JdbcReportStore::tag).list();
    }

    @Override
    public void replaceTags(UUID reportId, UUID ownerUserId, Collection<UUID> tagIds) {
        jdbc.sql("DELETE FROM portfolio_report_tag WHERE report_id = ?").param(bytes(reportId)).update();
        for (UUID tagId : tagIds) {
            jdbc.sql("INSERT INTO portfolio_report_tag (report_id, tag_id, owner_user_id) VALUES (?, ?, ?)")
                    .params(bytes(reportId), bytes(tagId), bytes(ownerUserId))
                    .update();
        }
    }

    @Override
    public Map<UUID, List<TagRow>> tagsOf(Collection<UUID> reportIds) {
        Map<UUID, List<TagRow>> result = new HashMap<>();
        if (reportIds.isEmpty()) {
            return result;
        }
        jdbc.sql("""
                        SELECT l.report_id, t.id, t.display_name, t.normalized_name, t.version
                        FROM portfolio_report_tag l JOIN report_tag t ON t.id = l.tag_id
                        WHERE l.report_id IN (:ids) ORDER BY t.normalized_name
                        """)
                .param("ids", bytes(reportIds))
                .query(rs -> {
                    result.computeIfAbsent(uuid(rs, "report_id"), key -> new ArrayList<>())
                            .add(new TagRow(
                                    uuid(rs, "id"), rs.getString("display_name"), rs.getString("normalized_name"),
                                    rs.getInt("version"), 0));
                });
        return result;
    }

    // --- 변환 ---

    private static ReportRow report(ResultSet rs, int rowNum) throws SQLException {
        return new ReportRow(
                uuid(rs, "id"),
                uuid(rs, "portfolio_id"),
                rs.getString("portfolio_name"),
                rs.getBoolean("portfolio_archived"),
                uuid(rs, "owner_user_id"),
                ReportStatus.valueOf(rs.getString("status")),
                Visibility.valueOf(rs.getString("visibility")),
                rs.getBoolean("hidden_by_operator"),
                rs.getObject("latest_revision_no", Integer.class),
                rs.getString("latest_title"),
                rs.getString("latest_summary"),
                instant(rs, "latest_published_at"),
                rs.getObject("plan_version_no", Integer.class),
                rs.getString("sort_title"),
                rs.getBoolean("has_unpublished_draft"),
                rs.getInt("version"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static SharedRow shared(ResultSet rs, int rowNum) throws SQLException {
        return new SharedRow(report(rs, rowNum), uuid(rs, "author_profile_id"), rs.getString("author_nickname"));
    }

    private static DraftRow draft(ResultSet rs, int rowNum) throws SQLException {
        return new DraftRow(
                uuid(rs, "report_id"),
                rs.getObject("base_revision_no", Integer.class),
                rs.getString("report_title"),
                rs.getString("report_summary"),
                rs.getString("body_markdown"),
                rs.getBoolean("ai_written"),
                rs.getInt("version"),
                instant(rs, "updated_at"));
    }

    private static RevisionRow revision(ResultSet rs, int rowNum) throws SQLException {
        return new RevisionRow(
                uuid(rs, "id"),
                uuid(rs, "report_id"),
                rs.getInt("revision_no"),
                rs.getString("report_title"),
                rs.getString("report_summary"),
                rs.getString("body_object_key"),
                rs.getString("body_sha256"),
                rs.getInt("body_chars"),
                rs.getString("outline_json"),
                rs.getInt("reading_minutes"),
                uuid(rs, "plan_version_id"),
                rs.getObject("plan_version_no", Integer.class),
                instant(rs, "created_at"));
    }

    private static TagRow tag(ResultSet rs, int rowNum) throws SQLException {
        return new TagRow(
                uuid(rs, "id"), rs.getString("display_name"), rs.getString("normalized_name"), rs.getInt("version"),
                rs.getInt("report_count"));
    }
}
