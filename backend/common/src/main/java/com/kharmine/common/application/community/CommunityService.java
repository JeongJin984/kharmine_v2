package com.kharmine.common.application.community;

import com.kharmine.common.application.community.BadgeService.BadgeView;
import com.kharmine.common.application.community.BadgeService.Subject;
import com.kharmine.common.application.community.CommunityRateLimiter.Action;
import com.kharmine.common.application.community.CommunityStore.BlockRow;
import com.kharmine.common.application.community.CommunityStore.CommentRow;
import com.kharmine.common.application.community.CommunityStore.Position;
import com.kharmine.common.application.community.CommunityStore.PostFilter;
import com.kharmine.common.application.community.CommunityStore.PostRow;
import com.kharmine.common.application.community.CommunityStore.ProfileRef;
import com.kharmine.common.application.community.CommunityStore.ReportRow;
import com.kharmine.common.application.community.CommunityStore.TagCount;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.community.CommunityRules;
import com.kharmine.common.domain.community.CommunityRules.ContentStatus;
import com.kharmine.common.domain.community.CommunityRules.ReportReason;
import com.kharmine.common.domain.community.CommunityRules.ReportTarget;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.UserAccount;
import com.kharmine.common.domain.report.TagRules.TagName;
import com.kharmine.common.domain.report.TagRules;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 커뮤니티 (SPEC 10장). 로그인 회원만 본다. 작성자는 공개 프로필 ID와 닉네임으로만 드러난다.
 *
 * <ul>
 *   <li>본인 글·댓글만 고치고 지운다. 남의 것은 403.</li>
 *   <li>HIDDEN(운영자 숨김)은 작성자와 운영 권한자만 본다. DELETED는 누구에게도 본문을 주지 않는다.</li>
 *   <li>차단한 사용자의 글은 피드에서 빠지고, 직접 열면 본문 없이 안내만 준다.</li>
 *   <li>커뮤니티 제한 중에는 글·댓글 쓰기·수정만 막힌다. 삭제·신고·차단은 된다.</li>
 *   <li>라벨은 종목을 단 글과 그 댓글에서, 그 종목에 대해서만 붙는다.</li>
 * </ul>
 */
@Service
public class CommunityService {

    /** 보는 사람. {@code moderator}는 운영 권한(community:moderate)이 있는지. */
    public record Viewer(UUID userId, boolean moderator) {
    }

    /**
     * @param mine 보는 사람이 작성자인지
     * @param withheld 차단한 작성자라 제목·본문을 주지 않는 경우
     */
    public record PostView(PostRow post, boolean mine, boolean withheld, List<BadgeView> badges) {
    }

    /** {@code bodyVisible}이 false면 본문을 주지 않는다(삭제됨·숨김·차단한 작성자). */
    public record CommentView(CommentRow comment, boolean mine, boolean bodyVisible, boolean blockedAuthor, List<BadgeView> badges) {
    }

    public record PostPage(List<PostView> items, Position next) {
    }

    public record CommentPage(List<CommentView> items, Position next) {
    }

    public record ReportResult(ReportRow report, boolean created) {
    }

    private static final int TAG_SUGGESTIONS = 10;

    private final CommunityStore store;
    private final BadgeService badges;
    private final UserAccountStore users;
    private final LedgerStore ledger;
    private final CommunityRateLimiter limiter;
    private final Ids ids;
    private final Clock clock;

    public CommunityService(
            CommunityStore store, BadgeService badges, UserAccountStore users, LedgerStore ledger,
            CommunityRateLimiter limiter, Ids ids, Clock clock) {
        this.store = store;
        this.badges = badges;
        this.users = users;
        this.ledger = ledger;
        this.limiter = limiter;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 글 ---

    @Transactional(readOnly = true)
    public PostPage posts(Viewer viewer, String tag, UUID instrumentId, String query, Position after, int limit) {
        PostFilter filter = new PostFilter(TagRules.searchKey(tag), instrumentId, CommunityRules.searchQuery(query));
        List<PostRow> rows = new ArrayList<>(store.listPosts(viewer.userId(), filter, after, limit + 1));
        Position next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            PostRow last = rows.get(rows.size() - 1);
            next = new Position(last.createdAt(), last.id());
        }
        List<Subject> subjects = rows.stream()
                .filter(row -> row.instrumentId() != null)
                .map(row -> new Subject(row.authorUserId(), row.instrumentId()))
                .toList();
        Map<Subject, List<BadgeView>> visible = badges.visibleBadges(subjects);
        List<PostView> items = rows.stream()
                .map(row -> new PostView(
                        row, row.authorUserId().equals(viewer.userId()), false, badgesOf(visible, row)))
                .toList();
        return new PostPage(items, next);
    }

    /** 태그 자동 완성: 이 사람의 피드에 보이는 글에 붙은 태그를 많이 쓰인 순으로. */
    @Transactional(readOnly = true)
    public List<TagCount> postTags(Viewer viewer, String text) {
        return store.postTags(viewer.userId(), TagRules.searchKey(text), TAG_SUGGESTIONS);
    }

    @Transactional(readOnly = true)
    public PostView post(Viewer viewer, UUID postId) {
        PostRow row = readablePost(viewer, postId);
        boolean mine = row.authorUserId().equals(viewer.userId());
        if (!mine && store.blockedUserIds(viewer.userId()).contains(row.authorUserId())) {
            // 차단한 사용자의 글: 있다는 것만 알리고 내용과 라벨은 주지 않는다.
            return new PostView(row, false, true, List.of());
        }
        Map<Subject, List<BadgeView>> visible = row.instrumentId() != null
                ? badges.visibleBadges(List.of(new Subject(row.authorUserId(), row.instrumentId())))
                : Map.of();
        return new PostView(row, mine, false, badgesOf(visible, row));
    }

    @Transactional
    public UUID createPost(UUID userId, List<String> tags, UUID instrumentId, String title, String body) {
        String cleanTitle = CommunityRules.title(title);
        String cleanBody = CommunityRules.postBody(body);
        List<TagName> cleanTags = CommunityRules.tags(tags);
        if (instrumentId != null && ledger.findInstrument(instrumentId).isEmpty()) {
            throw invalid("instrumentId", "카탈로그에 없는 종목입니다.");
        }
        requireNotRestricted(userId);
        limiter.acquire(userId, Action.WRITE);
        ProfileRef author = store.profileOfUser(userId).orElseThrow(CommunityService::notFound);
        UUID postId = ids.next();
        // 본문은 사용자가 쓴 글자뿐이다. 포트폴리오·투자 논리 리포트를 자동으로 붙이지 않는다.
        store.insertPost(postId, author, cleanTags, instrumentId, cleanTitle, cleanBody, clock.instant());
        return postId;
    }

    /** null인 항목은 그대로 둔다. */
    @Transactional
    public void updatePost(
            UUID userId, UUID postId, int expectedVersion, String title, String body, List<String> tags) {
        PostRow row = store.findPost(postId)
                .filter(post -> post.status() != ContentStatus.DELETED)
                .orElseThrow(CommunityService::notFound);
        requireOwner(row.authorUserId(), userId);
        if (row.status() != ContentStatus.VISIBLE) {
            throw forbidden("운영자가 숨긴 글은 고칠 수 없습니다.", "CONTENT_HIDDEN");
        }
        requireNotRestricted(userId);
        String cleanTitle = title == null ? row.title() : CommunityRules.title(title);
        String cleanBody = body == null ? row.bodyMarkdown() : CommunityRules.postBody(body);
        List<TagName> cleanTags = tags == null ? null : CommunityRules.tags(tags);
        if (!store.updatePost(postId, cleanTitle, cleanBody, expectedVersion, clock.instant())) {
            throw versionConflict();
        }
        if (cleanTags != null) {
            store.replaceTags(postId, cleanTags);
        }
    }

    /** 본인 글 삭제. 커뮤니티 제한 중에도 된다. 본문은 그 뒤로 어떤 응답에도 나가지 않는다. */
    @Transactional
    public void deletePost(UUID userId, UUID postId) {
        PostRow row = store.findPost(postId)
                .filter(post -> post.status() != ContentStatus.DELETED)
                .orElseThrow(CommunityService::notFound);
        requireOwner(row.authorUserId(), userId);
        store.setPostStatus(postId, ContentStatus.DELETED, clock.instant());
    }

    // --- 댓글 ---

    /** 댓글 목록에도 부모 글의 접근 범위가 그대로 적용된다. */
    @Transactional(readOnly = true)
    public CommentPage comments(Viewer viewer, UUID postId, Position after, int limit) {
        PostRow post = readablePost(viewer, postId);
        Set<UUID> blocked = store.blockedUserIds(viewer.userId());
        if (!post.authorUserId().equals(viewer.userId()) && blocked.contains(post.authorUserId())) {
            // 글 내용을 주지 않는 경우에는 댓글도 주지 않는다.
            return new CommentPage(List.of(), null);
        }
        List<CommentRow> rows = new ArrayList<>(store.listComments(postId, after, limit + 1));
        Position next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            CommentRow last = rows.get(rows.size() - 1);
            next = new Position(last.createdAt(), last.id());
        }
        boolean labelled = post.instrumentId() != null;
        Map<Subject, List<BadgeView>> visible = labelled
                ? badges.visibleBadges(rows.stream()
                        .map(row -> new Subject(row.authorUserId(), post.instrumentId()))
                        .toList())
                : Map.of();
        List<CommentView> items = new ArrayList<>();
        for (CommentRow row : rows) {
            boolean mine = row.authorUserId().equals(viewer.userId());
            boolean blockedAuthor = !mine && blocked.contains(row.authorUserId());
            boolean bodyVisible = !blockedAuthor
                    && (row.status() == ContentStatus.VISIBLE
                            || (row.status() == ContentStatus.HIDDEN && (mine || viewer.moderator())));
            List<BadgeView> shown = labelled && bodyVisible
                    ? visible.getOrDefault(new Subject(row.authorUserId(), post.instrumentId()), List.of())
                    : List.of();
            items.add(new CommentView(row, mine, bodyVisible, blockedAuthor, shown));
        }
        return new CommentPage(items, next);
    }

    @Transactional
    public UUID createComment(Viewer viewer, UUID postId, UUID parentCommentId, String body) {
        String cleanBody = CommunityRules.commentBody(body);
        PostRow post = readablePost(viewer, postId);
        if (post.status() != ContentStatus.VISIBLE) {
            throw forbidden("숨겨진 글에는 댓글을 쓸 수 없습니다.", "CONTENT_HIDDEN");
        }
        if (parentCommentId != null) {
            CommentRow parent = store.findComment(parentCommentId)
                    .filter(comment -> comment.postId().equals(postId) && comment.status() == ContentStatus.VISIBLE)
                    .orElseThrow(() -> invalid("parentCommentId", "답글을 달 댓글을 찾을 수 없습니다."));
            if (parent.parentCommentId() != null) {
                throw invalid("parentCommentId", "답글에는 다시 답글을 달 수 없습니다.");
            }
        }
        requireNotRestricted(viewer.userId());
        limiter.acquire(viewer.userId(), Action.WRITE);
        UUID commentId = ids.next();
        store.insertComment(commentId, postId, viewer.userId(), parentCommentId, cleanBody, clock.instant());
        return commentId;
    }

    @Transactional
    public CommentRow updateComment(UUID userId, UUID commentId, int expectedVersion, String body) {
        CommentRow row = store.findComment(commentId)
                .filter(comment -> comment.status() != ContentStatus.DELETED)
                .orElseThrow(CommunityService::notFound);
        requireOwner(row.authorUserId(), userId);
        if (row.status() != ContentStatus.VISIBLE) {
            throw forbidden("운영자가 숨긴 댓글은 고칠 수 없습니다.", "CONTENT_HIDDEN");
        }
        requireNotRestricted(userId);
        if (!store.updateComment(commentId, CommunityRules.commentBody(body), expectedVersion, clock.instant())) {
            throw versionConflict();
        }
        return store.findComment(commentId).orElseThrow();
    }

    @Transactional
    public void deleteComment(UUID userId, UUID commentId) {
        CommentRow row = store.findComment(commentId)
                .filter(comment -> comment.status() != ContentStatus.DELETED)
                .orElseThrow(CommunityService::notFound);
        requireOwner(row.authorUserId(), userId);
        store.setCommentStatus(commentId, ContentStatus.DELETED, clock.instant());
    }

    /** 방금 쓴 댓글 하나를 작성자 화면용으로 돌려준다. */
    @Transactional(readOnly = true)
    public CommentView ownComment(UUID userId, UUID commentId) {
        CommentRow row = store.findComment(commentId)
                .filter(comment -> comment.authorUserId().equals(userId))
                .orElseThrow(CommunityService::notFound);
        return new CommentView(row, true, row.status() != ContentStatus.DELETED, false, List.of());
    }

    // --- 신고 ---

    /** 같은 신고자·대상·사유의 미처리 신고가 있으면 새로 만들지 않고 그것을 돌려준다. 제한 중에도 된다. */
    @Transactional
    public ReportResult report(Viewer viewer, ReportTarget targetType, UUID targetId, ReportReason reason, String description) {
        if (targetType == null || targetId == null || reason == null) {
            throw invalid("targetType", "신고 대상과 사유를 골라 주세요.");
        }
        String cleanDescription = CommunityRules.reportDescription(description);
        UUID authorUserId;
        if (targetType == ReportTarget.POST) {
            authorUserId = readablePost(viewer, targetId).authorUserId();
        } else {
            CommentRow comment = store.findComment(targetId)
                    .filter(row -> row.status() != ContentStatus.DELETED)
                    .orElseThrow(CommunityService::notFound);
            readablePost(viewer, comment.postId());
            authorUserId = comment.authorUserId();
        }
        if (authorUserId.equals(viewer.userId())) {
            throw invalid("targetId", "본인 글은 신고할 수 없습니다. 지우려면 삭제를 쓰세요.");
        }
        var existing = store.findOpenReport(viewer.userId(), targetType, targetId, reason);
        if (existing.isPresent()) {
            return new ReportResult(existing.get(), false);
        }
        limiter.acquire(viewer.userId(), Action.REPORT);
        UUID reportId = ids.next();
        try {
            store.insertReport(reportId, viewer.userId(), targetType, targetId, reason, cleanDescription, clock.instant());
        } catch (DuplicateKeyException e) {
            // 동시에 같은 신고가 들어왔다. 고유 제약이 하나만 남긴다.
            return new ReportResult(
                    store.findOpenReport(viewer.userId(), targetType, targetId, reason).orElseThrow(() -> e), false);
        }
        return new ReportResult(store.findReport(reportId, viewer.userId()).orElseThrow(), true);
    }

    // --- 차단 ---

    @Transactional(readOnly = true)
    public List<BlockRow> blocks(UUID userId) {
        return store.blocks(userId);
    }

    /** 차단(여러 번 해도 결과가 같다). 대상은 공개 프로필 ID로만 가리킨다. */
    @Transactional
    public void block(UUID userId, UUID publicProfileId) {
        ProfileRef target = store.profileById(publicProfileId).orElseThrow(CommunityService::notFound);
        if (target.userId().equals(userId)) {
            throw invalid("publicProfileId", "자기 자신은 차단할 수 없습니다.");
        }
        limiter.acquire(userId, Action.BLOCK);
        store.block(userId, target.userId(), clock.instant());
    }

    @Transactional
    public void unblock(UUID userId, UUID publicProfileId) {
        // 없는 프로필이어도 결과는 같다(차단돼 있지 않음).
        store.profileById(publicProfileId).ifPresent(target -> store.unblock(userId, target.userId()));
    }

    // --- 내부 ---

    /** 읽을 수 있는 글: VISIBLE이거나, HIDDEN인데 작성자·운영 권한자. 그 밖은 없는 것과 같다(404). */
    private PostRow readablePost(Viewer viewer, UUID postId) {
        PostRow row = store.findPost(postId).orElseThrow(CommunityService::notFound);
        boolean readable = row.status() == ContentStatus.VISIBLE
                || (row.status() == ContentStatus.HIDDEN
                        && (row.authorUserId().equals(viewer.userId()) || viewer.moderator()));
        if (!readable) {
            throw notFound();
        }
        return row;
    }

    private static List<BadgeView> badgesOf(Map<Subject, List<BadgeView>> visible, PostRow row) {
        return row.instrumentId() != null
                ? visible.getOrDefault(new Subject(row.authorUserId(), row.instrumentId()), List.of())
                : List.of();
    }

    /** 커뮤니티 제한: 읽기·자산 기능은 그대로이고 글·댓글 쓰기만 막는다 (SPEC 5장). */
    private void requireNotRestricted(UUID userId) {
        Instant until = users.findById(userId).map(UserAccount::communityRestrictedUntil).orElse(null);
        if (until != null && until.isAfter(clock.instant())) {
            throw new DomainException(
                    ErrorCode.FORBIDDEN,
                    "커뮤니티 이용이 제한돼 있어 글과 댓글을 쓸 수 없습니다.",
                    Map.of("reason", "COMMUNITY_RESTRICTED", "until", until.toString()));
        }
    }

    private static void requireOwner(UUID authorUserId, UUID userId) {
        if (!authorUserId.equals(userId)) {
            throw forbidden("본인이 쓴 글만 고치거나 지울 수 있습니다.", "NOT_AUTHOR");
        }
    }

    private static DomainException forbidden(String message, String reason) {
        return new DomainException(ErrorCode.FORBIDDEN, message, Map.of("reason", reason));
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    private static DomainException versionConflict() {
        return new DomainException(
                ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
    }

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
