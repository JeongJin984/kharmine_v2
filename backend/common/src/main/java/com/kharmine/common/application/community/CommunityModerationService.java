package com.kharmine.common.application.community;

import com.kharmine.common.application.admin.OperatorGuard;
import com.kharmine.common.application.community.CommunityStore.CommentRow;
import com.kharmine.common.application.community.CommunityStore.PostRow;
import com.kharmine.common.application.community.ModerationStore.ReportState;
import com.kharmine.common.application.community.ModerationStore.SharedReportState;
import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.domain.community.CommunityRules.ContentStatus;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 커뮤니티 운영 (admin SPEC A3 커뮤니티 제한, A5 신고·숨김). 모두 {@code community:moderate} + 사유가 필요하고 감사 로그를
 * 남긴다. 운영자는 글·댓글·공개 리포트의 내용을 고치지 않고 숨기거나 되돌리기만 한다. 작성자가 지운 글·댓글은 되살리지 않는다.
 */
@Service
public class CommunityModerationService {

    public enum Decision {
        RESOLVED,
        DISMISSED
    }

    private final ModerationStore store;
    private final CommunityStore community;
    private final UserAccountStore users;
    private final OperatorGuard guard;
    private final AuditLog audit;
    private final Clock clock;

    public CommunityModerationService(
            ModerationStore store,
            CommunityStore community,
            UserAccountStore users,
            OperatorGuard guard,
            AuditLog audit,
            Clock clock) {
        this.store = store;
        this.community = community;
        this.users = users;
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
    }

    /** 기간을 정해 글·댓글 쓰기만 막는다. 읽기·자산 기능과 계정 상태는 그대로다. */
    @Transactional
    public void restrict(UUID actorId, UUID userId, Instant until, String reason, String requestId) {
        guard.require(actorId, Permissions.COMMUNITY_MODERATE);
        String why = OperatorGuard.reason(reason);
        users.findById(userId).orElseThrow(OperatorGuard::notFound);
        Instant now = clock.instant();
        if (until == null || !until.isAfter(now)) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "제한 종료 일시는 지금보다 뒤여야 합니다.", Map.of("field", "until"));
        }
        Instant before = store.communityRestrictedUntil(userId).orElse(null);
        store.setCommunityRestriction(userId, until, now);
        audit.operatorSuccess(actorId, "USER_COMMUNITY_RESTRICT", "USER", userId.toString(), why, requestId,
                restriction(before), restriction(until));
    }

    @Transactional
    public void clearRestriction(UUID actorId, UUID userId, String reason, String requestId) {
        guard.require(actorId, Permissions.COMMUNITY_MODERATE);
        String why = OperatorGuard.reason(reason);
        users.findById(userId).orElseThrow(OperatorGuard::notFound);
        Instant before = store.communityRestrictedUntil(userId).orElse(null);
        if (before == null || !before.isAfter(clock.instant())) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "커뮤니티 제한 중인 사용자가 아닙니다.");
        }
        store.setCommunityRestriction(userId, null, clock.instant());
        audit.operatorSuccess(actorId, "USER_COMMUNITY_RESTRICTION_CLEAR", "USER", userId.toString(), why, requestId,
                restriction(before), restriction(null));
    }

    /** 신고 처리·기각. 처리자와 사유를 남긴다. 이미 처리된 신고는 다시 바꾸지 않는다. */
    @Transactional
    public void closeReport(UUID actorId, UUID reportId, Decision decision, String reason, String requestId) {
        guard.require(actorId, Permissions.COMMUNITY_MODERATE);
        String why = OperatorGuard.reason(reason);
        ReportState report = store.findReport(reportId).orElseThrow(OperatorGuard::notFound);
        if (!store.closeReport(reportId, decision.name(), actorId, why)) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "이미 처리된 신고입니다.");
        }
        String action = decision == Decision.RESOLVED ? "COMMUNITY_REPORT_RESOLVE" : "COMMUNITY_REPORT_DISMISS";
        audit.operatorSuccess(actorId, action, "COMMUNITY_REPORT", reportId.toString(), why, requestId,
                Map.of("status", report.status()),
                Map.of("status", decision.name(), "targetType", report.targetType(),
                        "targetId", report.targetId().toString()));
    }

    @Transactional
    public void hidePost(UUID actorId, UUID postId, String reason, String requestId) {
        changePost(actorId, postId, ContentStatus.VISIBLE, ContentStatus.HIDDEN, "COMMUNITY_POST_HIDE", reason, requestId);
    }

    @Transactional
    public void restorePost(UUID actorId, UUID postId, String reason, String requestId) {
        changePost(actorId, postId, ContentStatus.HIDDEN, ContentStatus.VISIBLE, "COMMUNITY_POST_RESTORE", reason,
                requestId);
    }

    @Transactional
    public void hideComment(UUID actorId, UUID commentId, String reason, String requestId) {
        changeComment(actorId, commentId, ContentStatus.VISIBLE, ContentStatus.HIDDEN, "COMMUNITY_COMMENT_HIDE",
                reason, requestId);
    }

    @Transactional
    public void restoreComment(UUID actorId, UUID commentId, String reason, String requestId) {
        changeComment(actorId, commentId, ContentStatus.HIDDEN, ContentStatus.VISIBLE, "COMMUNITY_COMMENT_RESTORE",
                reason, requestId);
    }

    /**
     * 공개 리포트를 숨긴다. 남에게 바로 안 보이고, 작성자가 비공개로 돌렸다가 다시 공개해도 풀리지 않는다. 작성자는 자기 리포트를
     * 계속 읽고 고칠 수 있다. 공개하지 않은 리포트는 운영자가 다룰 수 없다.
     */
    @Transactional
    public void hideSharedReport(UUID actorId, UUID reportId, String reason, String requestId) {
        changeSharedReport(actorId, reportId, true, "SHARED_REPORT_HIDE", reason, requestId);
    }

    /** 숨김을 푼다. 작성자가 그 사이 비공개로 돌렸으면 비공개로 남는다. */
    @Transactional
    public void restoreSharedReport(UUID actorId, UUID reportId, String reason, String requestId) {
        changeSharedReport(actorId, reportId, false, "SHARED_REPORT_RESTORE", reason, requestId);
    }

    private void changeSharedReport(
            UUID actorId, UUID reportId, boolean hide, String action, String reason, String requestId) {
        guard.require(actorId, Permissions.COMMUNITY_MODERATE);
        String why = OperatorGuard.reason(reason);
        SharedReportState report = store.lockSharedReport(reportId).orElseThrow(OperatorGuard::notFound);
        if (report.hidden() == hide) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, hide ? "이미 숨겨진 상태입니다." : "숨겨진 리포트만 되돌릴 수 있습니다.");
        }
        if (hide && !report.shared()) {
            throw OperatorGuard.notFound();
        }
        store.setSharedReportHidden(reportId, hide);
        audit.operatorSuccess(actorId, action, "SHARED_REPORT", reportId.toString(), why, requestId,
                Map.of("hidden", !hide), Map.of("hidden", hide));
    }

    private void changePost(
            UUID actorId, UUID postId, ContentStatus from, ContentStatus to, String action, String reason,
            String requestId) {
        guard.require(actorId, Permissions.COMMUNITY_MODERATE);
        String why = OperatorGuard.reason(reason);
        PostRow post = community.findPost(postId).orElseThrow(OperatorGuard::notFound);
        requireTransition(post.status(), from);
        community.setPostStatus(postId, to, clock.instant());
        audit.operatorSuccess(actorId, action, "COMMUNITY_POST", postId.toString(), why, requestId,
                Map.of("status", from.name()), Map.of("status", to.name()));
    }

    private void changeComment(
            UUID actorId, UUID commentId, ContentStatus from, ContentStatus to, String action, String reason,
            String requestId) {
        guard.require(actorId, Permissions.COMMUNITY_MODERATE);
        String why = OperatorGuard.reason(reason);
        CommentRow comment = community.findComment(commentId).orElseThrow(OperatorGuard::notFound);
        requireTransition(comment.status(), from);
        community.setCommentStatus(commentId, to, clock.instant());
        audit.operatorSuccess(actorId, action, "COMMUNITY_COMMENT", commentId.toString(), why, requestId,
                Map.of("status", from.name()), Map.of("status", to.name()));
    }

    private static void requireTransition(ContentStatus current, ContentStatus expected) {
        if (current == ContentStatus.DELETED) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "작성자가 삭제한 글·댓글은 숨기거나 되살릴 수 없습니다.");
        }
        if (current != expected) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST,
                    expected == ContentStatus.VISIBLE ? "이미 숨겨진 상태입니다." : "숨겨진 글·댓글만 되돌릴 수 있습니다.");
        }
    }

    private static Map<String, Object> restriction(Instant until) {
        Map<String, Object> value = new HashMap<>();
        value.put("communityRestrictedUntil", until == null ? null : until.toString());
        return value;
    }
}
