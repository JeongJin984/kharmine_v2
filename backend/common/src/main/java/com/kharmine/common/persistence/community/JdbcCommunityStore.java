package com.kharmine.common.persistence.community;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.community.CommunityStore;
import com.kharmine.common.domain.community.CommunityRules.ContentStatus;
import com.kharmine.common.domain.community.CommunityRules.ReportReason;
import com.kharmine.common.domain.community.CommunityRules.ReportTarget;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.report.TagRules.TagName;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link CommunityStore}의 명시적 SQL 구현. */
@Repository
class JdbcCommunityStore implements CommunityStore {

    private static final String POST_SELECT = """
            SELECT p.id, p.author_user_id, p.public_profile_id, pp.nickname, p.instrument_id,
                   i.symbol, i.name AS instrument_name, p.title, p.body_markdown, p.status, p.created_at,
                   p.edited_at, p.version,
                   (SELECT COUNT(*) FROM community_comment c
                    WHERE c.post_id = p.id AND c.status = 'VISIBLE') AS comment_count
            FROM community_post p
            JOIN public_profile pp ON pp.id = p.public_profile_id
            LEFT JOIN instrument i ON i.id = p.instrument_id
            """;

    /** 피드에 보이는 글. 목록과 태그 자동 완성이 같은 조건을 쓴다. */
    private static final String IN_FEED = """
             WHERE p.status = 'VISIBLE'
               AND p.author_user_id NOT IN (SELECT b.blocked_user_id FROM user_block b WHERE b.blocker_user_id = ?)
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
            UUID id, ProfileRef author, List<TagName> tags, UUID instrumentId, String title, String body, Instant now) {
        jdbc.sql("""
                        INSERT INTO community_post (id, created_at, updated_at, version, author_user_id,
                            public_profile_id, instrument_id, title, body_markdown, status, edited_at)
                        VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, 'VISIBLE', NULL)
                        """)
                .params(bytes(id), utc(now), utc(now), bytes(author.userId()), bytes(author.publicProfileId()),
                        bytes(instrumentId), title, body)
                .update();
        insertTags(id, tags);
    }

    @Override
    public Optional<PostRow> findPost(UUID postId) {
        return withTags(jdbc.sql(POST_SELECT + " WHERE p.id = ?")
                        .param(bytes(postId))
                        .query(JdbcCommunityStore::post)
                        .list())
                .stream()
                .findFirst();
    }

    @Override
    public List<PostRow> listPosts(UUID viewerUserId, PostFilter filter, Position after, int limit) {
        StringBuilder sql = new StringBuilder(POST_SELECT).append(IN_FEED);
        List<Object> params = new ArrayList<>();
        params.add(bytes(viewerUserId));
        if (filter.normalizedTag() != null) {
            sql.append("""
                     AND EXISTS (SELECT 1 FROM community_post_tag t
                                 WHERE t.post_id = p.id AND t.normalized_name LIKE ?)
                    """);
            params.add(contains(filter.normalizedTag()));
        }
        if (filter.instrumentId() != null) {
            sql.append(" AND p.instrument_id = ?");
            params.add(bytes(filter.instrumentId()));
        }
        if (filter.query() != null) {
            String pattern = contains(filter.query());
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
        return withTags(jdbc.sql(sql.toString()).params(params).query(JdbcCommunityStore::post).list());
    }

    @Override
    public List<TagCount> postTags(UUID viewerUserId, String normalizedText, int limit) {
        return jdbc.sql("""
                        SELECT MIN(t.display_name) AS name, COUNT(*) AS post_count
                        FROM community_post_tag t JOIN community_post p ON p.id = t.post_id
                        """ + IN_FEED + """
                         AND t.normalized_name LIKE ?
                        GROUP BY t.normalized_name ORDER BY post_count DESC, t.normalized_name LIMIT ?
                        """)
                .params(bytes(viewerUserId), contains(normalizedText == null ? "" : normalizedText), limit)
                .query((rs, n) -> new TagCount(rs.getString("name"), rs.getInt("post_count")))
                .list();
    }

    @Override
    public void replaceTags(UUID postId, List<TagName> tags) {
        jdbc.sql("DELETE FROM community_post_tag WHERE post_id = ?").param(bytes(postId)).update();
        insertTags(postId, tags);
    }

    private void insertTags(UUID postId, List<TagName> tags) {
        for (int i = 0; i < tags.size(); i++) {
            jdbc.sql("INSERT INTO community_post_tag (post_id, normalized_name, display_name, position) VALUES (?, ?, ?, ?)")
                    .params(bytes(postId), tags.get(i).normalized(), tags.get(i).display(), i)
                    .update();
        }
    }

    /** 읽은 글들의 태그를 한 번에 붙인다. */
    private List<PostRow> withTags(List<PostRow> posts) {
        if (posts.isEmpty()) {
            return posts;
        }
        Map<UUID, List<String>> tags = new HashMap<>();
        jdbc.sql("SELECT post_id, display_name FROM community_post_tag WHERE post_id IN (:ids) ORDER BY post_id, position")
                .param("ids", posts.stream().map(post -> bytes(post.id())).toList())
                .query((ResultSet rs) -> {
                    tags.computeIfAbsent(uuid(rs, "post_id"), id -> new ArrayList<>()).add(rs.getString("display_name"));
                });
        return posts.stream()
                .map(p -> new PostRow(
                        p.id(), p.authorUserId(), p.publicProfileId(), p.authorNickname(),
                        List.copyOf(tags.getOrDefault(p.id(), List.of())), p.instrumentId(), p.instrumentSymbol(),
                        p.instrumentName(), p.title(), p.bodyMarkdown(), p.status(), p.createdAt(), p.editedAt(),
                        p.version(), p.commentCount()))
                .toList();
    }

    /** LIKE 특수문자는 글자 그대로 찾는다. 검색어는 값으로만 넘긴다. */
    private static String contains(String text) {
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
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
                List.of(),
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
