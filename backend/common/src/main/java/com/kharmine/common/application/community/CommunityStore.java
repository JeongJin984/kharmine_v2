package com.kharmine.common.application.community;

import com.kharmine.common.domain.community.CommunityRules.ContentStatus;
import com.kharmine.common.domain.community.CommunityRules.ReportReason;
import com.kharmine.common.domain.community.CommunityRules.ReportTarget;
import com.kharmine.common.domain.report.TagRules.TagName;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 커뮤니티 저장소 (DB 8장). 구현은 persistence 패키지.
 * {@code authorUserId}는 서버 안에서만 쓴다(본인 여부·차단·라벨 판정). 공개 응답에는 넣지 않는다.
 */
public interface CommunityStore {

    record PostRow(
            UUID id,
            UUID authorUserId,
            UUID publicProfileId,
            String authorNickname,
            List<String> tags,
            UUID instrumentId,
            String instrumentSymbol,
            String instrumentName,
            String title,
            String bodyMarkdown,
            ContentStatus status,
            Instant createdAt,
            Instant editedAt,
            int version,
            int commentCount) {
    }

    record CommentRow(
            UUID id,
            UUID postId,
            UUID authorUserId,
            UUID publicProfileId,
            String authorNickname,
            UUID parentCommentId,
            String bodyMarkdown,
            ContentStatus status,
            Instant createdAt,
            Instant editedAt,
            int version) {
    }

    record ReportRow(
            UUID id, ReportTarget targetType, UUID targetId, ReportReason reason, String description, String status,
            Instant createdAt) {
    }

    record BlockRow(UUID blockedUserId, UUID publicProfileId, String nickname, Instant createdAt) {
    }

    record ProfileRef(UUID userId, UUID publicProfileId, String nickname) {
    }

    /** 목록 조건. null인 항목은 조건 없음. */
    record PostFilter(String normalizedTag, UUID instrumentId, String query) {
    }

    /** 자동 완성에 보일 태그와 그 태그가 붙은 글 수. */
    record TagCount(String name, int count) {
    }

    record Position(Instant createdAt, UUID id) {
    }

    Optional<ProfileRef> profileOfUser(UUID userId);

    Optional<ProfileRef> profileById(UUID publicProfileId);

    // --- 글 ---

    void insertPost(
            UUID id, ProfileRef author, List<TagName> tags, UUID instrumentId, String title, String body, Instant now);

    Optional<PostRow> findPost(UUID postId);

    /** 피드: VISIBLE만, 보는 사람이 차단한 작성자의 글은 빼고, 최신순. */
    List<PostRow> listPosts(UUID viewerUserId, PostFilter filter, Position after, int limit);

    /**
     * 피드에 보이는 글의 태그만, 많이 쓰인 순. {@link #listPosts}와 같은 글을 센다.
     *
     * @param normalizedText 태그 이름에 들어 있는 글자. null이면 모두
     */
    List<TagCount> postTags(UUID viewerUserId, String normalizedText, int limit);

    void replaceTags(UUID postId, List<TagName> tags);

    boolean updatePost(UUID postId, String title, String body, int expectedVersion, Instant now);

    void setPostStatus(UUID postId, ContentStatus status, Instant now);

    // --- 댓글 ---

    void insertComment(UUID id, UUID postId, UUID authorUserId, UUID parentCommentId, String body, Instant now);

    Optional<CommentRow> findComment(UUID commentId);

    /** 작성 순. */
    List<CommentRow> listComments(UUID postId, Position after, int limit);

    boolean updateComment(UUID commentId, String body, int expectedVersion, Instant now);

    void setCommentStatus(UUID commentId, ContentStatus status, Instant now);

    // --- 신고 ---

    Optional<ReportRow> findOpenReport(UUID reporterUserId, ReportTarget targetType, UUID targetId, ReportReason reason);

    void insertReport(
            UUID id, UUID reporterUserId, ReportTarget targetType, UUID targetId, ReportReason reason,
            String description, Instant now);

    Optional<ReportRow> findReport(UUID reportId, UUID reporterUserId);

    // --- 차단 ---

    void block(UUID blockerUserId, UUID blockedUserId, Instant now);

    void unblock(UUID blockerUserId, UUID blockedUserId);

    List<BlockRow> blocks(UUID blockerUserId);

    Set<UUID> blockedUserIds(UUID blockerUserId);
}
