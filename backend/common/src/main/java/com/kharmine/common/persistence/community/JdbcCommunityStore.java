package com.kharmine.common.persistence.community;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.community.CommunityStore;
import com.kharmine.common.domain.community.CommunityRules.BoardType;
import com.kharmine.common.domain.community.CommunityRules.ContentStatus;
import com.kharmine.common.domain.community.CommunityRules.ReportReason;
import com.kharmine.common.domain.community.CommunityRules.ReportTarget;
import com.kharmine.common.domain.id.UuidV7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link CommunityStore}의 명시적 SQL 구현. */
@Repository
class JdbcCommunityStore implements CommunityStore {

    private static final String POST_SELECT = """
            SELECT p.id, p.author_user_id, p.public_profile_id, pp.nickname, p.board_type, p.instrument_id,
                   i.symbol, i.name AS instrument_name, p.title, p.body_markdown, p.status, p.created_at,
                   p.edited_at, p.version,
                   (SELECT COUNT(*) FROM community_comment c
                    WHERE c.post_id = p.id AND c.status = 'VISIBLE') AS comment_count
            FROM community_post p
            JOIN public_profile pp ON pp.id = p.public_profile_id
            LEFT JOIN instrument i ON i.id = p.instrument_id
            """;

    private static final String COMMENT_SELECT = """
            SELECT c.id, c.post_id, c.author_user_id, pp.id AS public_profile_id, pp.nickname,
                   c.parent_comment_id, c.body_markdown, c.status, c.created_at, c.edited_at, c.version
            FROM community_comment c JOIN public_profile pp ON pp.user_id = c.author_user_id
            """;

    private final JdbcClient jdbc;

    JdbcCommunityStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ProfileRef> profileOfUser(UUID userId) {
        return jdbc.sql("SELECT user_id, id, nickname FROM public_profile WHERE user_id = ?")
                .param(bytes(userId))
                .query(JdbcCommunityStore::profile)
                .optional();
    }

    @Override
    public Optional<ProfileRef> profileById(UUID publicProfileId) {
        return jdbc.sql("SELECT user_id, id, nickname FROM public_profile WHERE id = ?")
                .param(bytes(publicProfileId))
                .query(JdbcCommunityStore::profile)
                .optional();
    }

    // --- 글 ---

    @Override
    public void insertPost(
            UUID id, ProfileRef author, BoardType boardType, UUID instrumentId, String title, String body, Instant now) {
        jdbc.sql("""
                        INSERT INTO community_post (id, created_at, updated_at, version, author_user_id,
                            public_profile_id, board_type, instrument_id, title, body_markdown, status, edited_at)
                        VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, 'VISIBLE', NULL)
                        """)
                .params(bytes(id), utc(now), utc(now), bytes(author.userId()), bytes(author.publicProfileId()),
                        boardType.name(), bytes(instrumentId), title, body)
                .update();
    }

    @Override
    public Optional<PostRow> findPost(UUID postId) {
        return jdbc.sql(POST_SELECT + " WHERE p.id = ?").param(bytes(postId)).query(JdbcCommunityStore::post).optional();
    }

    @Override
    public List<PostRow> listPosts(UUID viewerUserId, PostFilter filter, Position after, int limit) {
        StringBuilder sql = new StringBuilder(POST_SELECT).append("""
                 WHERE p.status = 'VISIBLE'
                   AND p.author_user_id NOT IN (SELECT b.blocked_user_id FROM user_block b WHERE b.blocker_user_id = ?)
                """);
        List<Object> params = new ArrayList<>();
        params.add(bytes(viewerUserId));
        if (filter.boardType() != null) {
            sql.append(" AND p.board_type = ?");
            params.add(filter.boardType().name());
        }
        if (filter.instrumentId() != null) {
            sql.append(" AND p.instrument_id = ?");
            params.add(bytes(filter.instrumentId()));
        }
        if (filter.query() != null) {
            // LIKE 특수문자는 글자 그대로 찾는다. 검색어는 값으로만 넘긴다.
            String pattern = "%" + filter.query().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (p.title LIKE ? OR p.body_markdown LIKE ?)");
            params.add(pattern);
            params.add(pattern);
        }
        if (after != null) {
            sql.append(" AND (p.created_at, p.id) < (?, ?)");
            params.add(utc(after.createdAt()));
            params.add(bytes(after.id()));
        }
        sql.append(" ORDER BY p.created_at DESC, p.id DESC LIMIT ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(JdbcCommunityStore::post).list();
    }

    @Override
    public boolean updatePost(UUID postId, String title, String body, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE community_post
                        SET title = ?, body_markdown = ?, edited_at = ?, updated_at = ?, version = version + 1
                        WHERE id = ? AND version = ? AND status = 'VISIBLE'
                        """)
                .params(title, body, utc(now), utc(now), bytes(postId), expectedVersion)
                .update() == 1;
    }

    @Override
    public void setPostStatus(UUID postId, ContentStatus status, Instant now) {
        jdbc.sql("UPDATE community_post SET status = ?, updated_at = ?, version = version + 1 WHERE id = ?")
                .params(status.name(), utc(now), bytes(postId))
                .update();
    }

    // --- 댓글 ---

    @Override
    public void insertComment(
            UUID id, UUID postId, UUID authorUserId, UUID parentCommentId, String body, Instant now) {
        jdbc.sql("""
                        INSERT INTO community_comment (id, created_at, updated_at, version, post_id, author_user_id,
                            parent_comment_id, body_markdown, status, edited_at)
                        VALUES (?, ?, ?, 0, ?, ?, ?, ?, 'VISIBLE', NULL)
                        """)
                .params(bytes(id), utc(now), utc(now), bytes(postId), bytes(authorUserId), bytes(parentCommentId),
                        body)
                .update();
    }

    @Override
    public Optional<CommentRow> findComment(UUID commentId) {
        return jdbc.sql(COMMENT_SELECT + " WHERE c.id = ?")
                .param(bytes(commentId))
                .query(JdbcCommunityStore::comment)
                .optional();
    }

    @Override
    public List<CommentRow> listComments(UUID postId, Position after, int limit) {
        StringBuilder sql = new StringBuilder(COMMENT_SELECT).append(" WHERE c.post_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(bytes(postId));
        if (after != null) {
            sql.append(" AND (c.created_at, c.id) > (?, ?)");
            params.add(utc(after.createdAt()));
            params.add(bytes(after.id()));
        }
        sql.append(" ORDER BY c.created_at, c.id LIMIT ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(JdbcCommunityStore::comment).list();
    }

    @Override
    public boolean updateComment(UUID commentId, String body, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE community_comment
                        SET body_markdown = ?, edited_at = ?, updated_at = ?, version = version + 1
                        WHERE id = ? AND version = ? AND status = 'VISIBLE'
                        """)
                .params(body, utc(now), utc(now), bytes(commentId), expectedVersion)
                .update() == 1;
    }

    @Override
    public void setCommentStatus(UUID commentId, ContentStatus status, Instant now) {
        jdbc.sql("UPDATE community_comment SET status = ?, updated_at = ?, version = version + 1 WHERE id = ?")
                .params(status.name(), utc(now), bytes(commentId))
                .update();
    }

    // --- 신고 ---

    @Override
    public Optional<ReportRow> findOpenReport(
            UUID reporterUserId, ReportTarget targetType, UUID targetId, ReportReason reason) {
        return jdbc.sql("""
                        SELECT id, target_type, target_id, reason_code, description, status, created_at
                        FROM community_report
                        WHERE reporter_user_id = ? AND target_type = ? AND target_id = ? AND reason_code = ?
                          AND status = 'OPEN'
                        """)
                .params(bytes(reporterUserId), targetType.name(), bytes(targetId), reason.name())
                .query(JdbcCommunityStore::report)
                .optional();
    }

    @Override
    public void insertReport(
            UUID id, UUID reporterUserId, ReportTarget targetType, UUID targetId, ReportReason reason,
            String description, Instant now) {
        jdbc.sql("""
                        INSERT INTO community_report (id, reporter_user_id, target_type, target_id, reason_code,
                            description, status, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, 'OPEN', ?)
                        """)
                .params(bytes(id), bytes(reporterUserId), targetType.name(), bytes(targetId), reason.name(),
                        description, utc(now))
                .update();
    }

    @Override
    public Optional<ReportRow> findReport(UUID reportId, UUID reporterUserId) {
        return jdbc.sql("""
                        SELECT id, target_type, target_id, reason_code, description, status, created_at
                        FROM community_report WHERE id = ? AND reporter_user_id = ?
                        """)
                .params(bytes(reportId), bytes(reporterUserId))
                .query(JdbcCommunityStore::report)
                .optional();
    }

    // --- 차단 ---

    @Override
    public void block(UUID blockerUserId, UUID blockedUserId, Instant now) {
        jdbc.sql("INSERT IGNORE INTO user_block (blocker_user_id, blocked_user_id, created_at) VALUES (?, ?, ?)")
                .params(bytes(blockerUserId), bytes(blockedUserId), utc(now))
                .update();
    }

    @Override
    public void unblock(UUID blockerUserId, UUID blockedUserId) {
        jdbc.sql("DELETE FROM user_block WHERE blocker_user_id = ? AND blocked_user_id = ?")
                .params(bytes(blockerUserId), bytes(blockedUserId))
                .update();
    }

    @Override
    public List<BlockRow> blocks(UUID blockerUserId) {
        return jdbc.sql("""
                        SELECT b.blocked_user_id, pp.id AS public_profile_id, pp.nickname, b.created_at
                        FROM user_block b JOIN public_profile pp ON pp.user_id = b.blocked_user_id
                        WHERE b.blocker_user_id = ? ORDER BY b.created_at DESC
                        """)
                .param(bytes(blockerUserId))
                .query((rs, rowNum) -> new BlockRow(
                        uuid(rs, "blocked_user_id"), uuid(rs, "public_profile_id"), rs.getString("nickname"),
                        instant(rs, "created_at")))
                .list();
    }

    @Override
    public Set<UUID> blockedUserIds(UUID blockerUserId) {
        Set<UUID> ids = new HashSet<>();
        jdbc.sql("SELECT blocked_user_id FROM user_block WHERE blocker_user_id = ?")
                .param(bytes(blockerUserId))
                .query(byte[].class)
                .list()
                .forEach(row -> ids.add(UuidV7.fromBytes(row)));
        return ids;
    }

    // --- 변환 ---

    private static ProfileRef profile(ResultSet rs, int rowNum) throws SQLException {
        return new ProfileRef(uuid(rs, "user_id"), uuid(rs, "id"), rs.getString("nickname"));
    }

    private static PostRow post(ResultSet rs, int rowNum) throws SQLException {
        return new PostRow(
                uuid(rs, "id"),
                uuid(rs, "author_user_id"),
                uuid(rs, "public_profile_id"),
                rs.getString("nickname"),
                BoardType.valueOf(rs.getString("board_type")),
                uuid(rs, "instrument_id"),
                rs.getString("symbol"),
                rs.getString("instrument_name"),
                rs.getString("title"),
                rs.getString("body_markdown"),
                ContentStatus.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                instant(rs, "edited_at"),
                rs.getInt("version"),
                rs.getInt("comment_count"));
    }

    private static CommentRow comment(ResultSet rs, int rowNum) throws SQLException {
        return new CommentRow(
                uuid(rs, "id"),
                uuid(rs, "post_id"),
                uuid(rs, "author_user_id"),
                uuid(rs, "public_profile_id"),
                rs.getString("nickname"),
                uuid(rs, "parent_comment_id"),
                rs.getString("body_markdown"),
                ContentStatus.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                instant(rs, "edited_at"),
                rs.getInt("version"));
    }

    private static ReportRow report(ResultSet rs, int rowNum) throws SQLException {
        return new ReportRow(
                uuid(rs, "id"),
                ReportTarget.valueOf(rs.getString("target_type")),
                uuid(rs, "target_id"),
                ReportReason.valueOf(rs.getString("reason_code")),
                rs.getString("description"),
                rs.getString("status"),
                instant(rs, "created_at"));
    }
}
