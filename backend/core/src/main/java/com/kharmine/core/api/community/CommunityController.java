package com.kharmine.core.api.community;

import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.community.BadgeService.BadgeView;
import com.kharmine.common.application.community.BadgeStore.Preference;
import com.kharmine.common.application.community.CommunityService;
import com.kharmine.common.application.community.CommunityService.CommentPage;
import com.kharmine.common.application.community.CommunityService.CommentView;
import com.kharmine.common.application.community.CommunityService.PostPage;
import com.kharmine.common.application.community.CommunityService.PostView;
import com.kharmine.common.application.community.CommunityService.ReportResult;
import com.kharmine.common.application.community.CommunityService.Viewer;
import com.kharmine.common.application.community.CommunityStore.CommentRow;
import com.kharmine.common.application.community.CommunityStore.Position;
import com.kharmine.common.application.community.CommunityStore.PostRow;
import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.community.BadgeRules.BadgeCode;
import com.kharmine.common.domain.community.CommunityRules.ContentStatus;
import com.kharmine.common.domain.community.CommunityRules.ReportReason;
import com.kharmine.common.domain.community.CommunityRules.ReportTarget;
import com.kharmine.common.domain.report.TagRules;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * 커뮤니티·차단·라벨 설정 (REST_API 2.4). 로그인 회원만 쓴다.
 *
 * <p>응답의 작성자는 공개 프로필 ID와 닉네임뿐이다. 로그인 ID·이메일·내부 사용자 ID·계좌·금액·수량·비중은 어떤 응답에도 없다.
 * 라벨은 종목을 단 글과 그 댓글에서만 나가고, 문구·기준 안내·계산 시각·데모 여부만 담는다.
 */
@RestController
@RequestMapping("/api/v1")
class CommunityController {

    private static final String MODERATE = "community:moderate";

    // --- 요청·응답 형태 ---

    record PostRequest(List<String> tags, String instrumentId, String title, String bodyMarkdown) {
    }

    record PostPatch(String title, String bodyMarkdown, List<String> tags) {
    }

    record CommentRequest(String parentCommentId, String bodyMarkdown) {
    }

    record CommentPatch(String bodyMarkdown) {
    }

    record ReportRequest(String targetType, String targetId, String reasonCode, String description) {
    }

    record BadgePreferenceRequest(Boolean enabled, List<String> hiddenInstrumentIds) {
    }

    record PostTagResponse(String name, int postCount) {
    }

    record AuthorResponse(UUID publicProfileId, String nickname) {
    }

    record InstrumentResponse(UUID instrumentId, String symbol, String name) {
    }

    /** {@code text}는 "보유 중(본인 입력)" 같은 고정 문구, {@code tooltip}은 "본인 입력 기준, 확인되지 않음". */
    record BadgeResponse(BadgeCode code, String text, String tooltip, Instant calculatedAt, boolean demo) {

        static List<BadgeResponse> list(List<BadgeView> badges) {
            return badges.stream()
                    .map(badge -> new BadgeResponse(
                            badge.code(), badge.text(), badge.tooltip(), badge.calculatedAt(), badge.demo()))
                    .toList();
        }
    }

    /**
     * @param bodyMarkdown 목록에서는 null. 차단한 작성자의 글도 null이다({@code blockedAuthor=true})
     * @param status VISIBLE 또는 HIDDEN(작성자·운영 권한자에게만 보인다)
     */
    record PostResponse(
            UUID postId,
            List<String> tags,
            InstrumentResponse instrument,
            String title,
            String bodyMarkdown,
            ContentStatus status,
            AuthorResponse author,
            List<BadgeResponse> badges,
            int commentCount,
            Instant createdAt,
            Instant editedAt,
            boolean mine,
            boolean blockedAuthor,
            int version) {

        static PostResponse of(PostView view, boolean withBody) {
            PostRow post = view.post();
            boolean withheld = view.withheld();
            return new PostResponse(
                    post.id(), withheld ? List.of() : post.tags(),
                    post.instrumentId() == null
                            ? null
                            : new InstrumentResponse(post.instrumentId(), post.instrumentSymbol(), post.instrumentName()),
                    withheld ? null : post.title(),
                    withBody && !withheld ? post.bodyMarkdown() : null,
                    post.status(),
                    new AuthorResponse(post.publicProfileId(), post.authorNickname()),
                    BadgeResponse.list(view.badges()), post.commentCount(), post.createdAt(), post.editedAt(),
                    view.mine(), withheld, post.version());
        }
    }

    /** 삭제됐거나 볼 수 없는 댓글은 자리만 남는다(bodyMarkdown·author가 null). 답글의 맥락을 지키기 위해서다. */
    record CommentResponse(
            UUID commentId,
            UUID postId,
            UUID parentCommentId,
            String bodyMarkdown,
            ContentStatus status,
            AuthorResponse author,
            List<BadgeResponse> badges,
            Instant createdAt,
            Instant editedAt,
            boolean mine,
            boolean blockedAuthor,
            int version) {

        static CommentResponse of(CommentView view) {
            CommentRow comment = view.comment();
            boolean shown = view.bodyVisible();
            return new CommentResponse(
                    comment.id(), comment.postId(), comment.parentCommentId(),
                    shown ? comment.bodyMarkdown() : null, comment.status(),
                    shown ? new AuthorResponse(comment.publicProfileId(), comment.authorNickname()) : null,
                    BadgeResponse.list(view.badges()), comment.createdAt(), shown ? comment.editedAt() : null,
                    view.mine(), view.blockedAuthor(), comment.version());
        }
    }

    record ReportResponse(
            UUID reportId, ReportTarget targetType, UUID targetId, ReportReason reasonCode, String status,
            Instant createdAt) {
    }

    record BlockResponse(UUID publicProfileId, String nickname, Instant blockedAt) {
    }

    record BadgePreferenceResponse(boolean enabled, List<UUID> hiddenInstrumentIds, int version) {

        static BadgePreferenceResponse of(Preference preference) {
            return new BadgePreferenceResponse(
                    preference.enabled(), List.copyOf(new TreeSet<>(preference.hiddenInstrumentIds())),
                    preference.version());
        }
    }

    private final CommunityService community;
    private final BadgeService badges;
    private final Idempotency idempotency;
    private final JsonMapper json;

    CommunityController(CommunityService community, BadgeService badges, Idempotency idempotency, JsonMapper json) {
        this.community = community;
        this.badges = badges;
        this.idempotency = idempotency;
        this.json = json;
    }

    // --- 글 ---

    /** 피드. 최신순만 지원한다. 차단한 사용자의 글은 빠진다. 본문은 넣지 않는다. */
    @GetMapping("/posts")
    ApiResponse<ApiResponses.Page<PostResponse>> posts(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false, name = "q") String query,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        if (sort != null && !sort.isBlank() && !sort.equals("-createdAt")) {
            throw ApiSupport.invalid("sort", "sort는 -createdAt만 쓸 수 있습니다.");
        }
        String tagKey = TagRules.searchKey(tag);
        UUID instrument = ApiSupport.uuid(instrumentId, "instrumentId");
        int size = ApiSupport.limit(limit);
        String normalizedQuery = query == null || query.isBlank() ? "" : query.strip();
        String binding = String.join(
                "|", user.userId().toString(), "posts", tagKey == null ? "" : tagKey, String.valueOf(instrument),
                normalizedQuery, Integer.toString(size));
        PostPage page = community.posts(
                viewer(user, authentication), tag, instrument, query, position(binding, cursor), size);
        return ApiResponses.of(
                new ApiResponses.Page<>(
                        page.items().stream().map(view -> PostResponse.of(view, false)).toList(),
                        cursor(binding, page.next())),
                request);
    }

    /** 태그 자동 완성: 피드에 보이는 글에 붙은 태그, 많이 쓰인 순 10개. {@code q}가 없으면 가장 많이 쓰인 태그. */
    @GetMapping("/post-tags")
    ApiResponse<ApiResponses.Page<PostTagResponse>> postTags(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @RequestParam(required = false, name = "q") String query,
            HttpServletRequest request) {
        return ApiResponses.page(
                community.postTags(viewer(user, authentication), query).stream()
                        .map(tag -> new PostTagResponse(tag.name(), tag.count()))
                        .toList(),
                request);
    }

    @PostMapping("/posts")
    ResponseEntity<ApiResponse<PostResponse>> createPost(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody PostRequest body,
            HttpServletRequest request) {
        UUID instrument = ApiSupport.uuid(body.instrumentId(), "instrumentId");
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/posts", idempotencyKey, hash(body),
                () -> community.createPost(user.userId(), body.tags(), instrument, body.title(), body.bodyMarkdown()));
        PostView view = community.post(viewer(user, authentication), outcome.resourceId());
        return ResponseEntity.created(URI.create("/api/v1/posts/" + view.post().id()))
                .eTag(ApiSupport.etag(view.post().version()))
                .body(ApiResponses.of(PostResponse.of(view, true), request));
    }

    /** 글 + 지금 공개되는 라벨. */
    @GetMapping("/posts/{postId}")
    ResponseEntity<ApiResponse<PostResponse>> post(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @PathVariable UUID postId,
            HttpServletRequest request) {
        PostView view = community.post(viewer(user, authentication), postId);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(view.post().version()))
                .body(ApiResponses.of(PostResponse.of(view, true), request));
    }

    @PatchMapping(
            value = "/posts/{postId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<PostResponse>> updatePost(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @PathVariable UUID postId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody PostPatch body,
            HttpServletRequest request) {
        community.updatePost(
                user.userId(), postId, ApiSupport.expectedVersion(ifMatch), body.title(), body.bodyMarkdown(), body.tags());
        PostView view = community.post(viewer(user, authentication), postId);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(view.post().version()))
                .body(ApiResponses.of(PostResponse.of(view, true), request));
    }

    @DeleteMapping("/posts/{postId}")
    ResponseEntity<Void> deletePost(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID postId) {
        community.deletePost(user.userId(), postId);
        return ResponseEntity.noContent().build();
    }

    // --- 댓글 ---

    /** 댓글(작성 순). 부모 글을 볼 수 없으면 댓글도 볼 수 없다. */
    @GetMapping("/posts/{postId}/comments")
    ApiResponse<ApiResponses.Page<CommentResponse>> comments(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @PathVariable UUID postId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        int size = ApiSupport.limit(limit);
        String binding = user.userId() + "|comments|" + postId + "|" + size;
        CommentPage page =
                community.comments(viewer(user, authentication), postId, position(binding, cursor), size);
        return ApiResponses.of(
                new ApiResponses.Page<>(
                        page.items().stream().map(CommentResponse::of).toList(), cursor(binding, page.next())),
                request);
    }

    @PostMapping("/posts/{postId}/comments")
    ResponseEntity<ApiResponse<CommentResponse>> createComment(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @PathVariable UUID postId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody CommentRequest body,
            HttpServletRequest request) {
        UUID parent = ApiSupport.uuid(body.parentCommentId(), "parentCommentId");
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/posts/" + postId + "/comments", idempotencyKey, hash(body),
                () -> community.createComment(viewer(user, authentication), postId, parent, body.bodyMarkdown()));
        CommentView view = community.ownComment(user.userId(), outcome.resourceId());
        return ResponseEntity.created(URI.create("/api/v1/posts/" + postId + "/comments"))
                .eTag(ApiSupport.etag(view.comment().version()))
                .body(ApiResponses.of(CommentResponse.of(view), request));
    }

    @PatchMapping(
            value = "/comments/{commentId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<CommentResponse>> updateComment(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID commentId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody CommentPatch body,
            HttpServletRequest request) {
        community.updateComment(user.userId(), commentId, ApiSupport.expectedVersion(ifMatch), body.bodyMarkdown());
        CommentView view = community.ownComment(user.userId(), commentId);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(view.comment().version()))
                .body(ApiResponses.of(CommentResponse.of(view), request));
    }

    @DeleteMapping("/comments/{commentId}")
    ResponseEntity<Void> deleteComment(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID commentId) {
        community.deleteComment(user.userId(), commentId);
        return ResponseEntity.noContent().build();
    }

    // --- 신고 ---

    /** 신고. 같은 미처리 신고가 있으면 새로 만들지 않고 그것을 200으로 돌려준다. */
    @PostMapping("/community-reports")
    ResponseEntity<ApiResponse<ReportResponse>> report(
            @AuthenticationPrincipal AuthenticatedUser user,
            Authentication authentication,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ReportRequest body,
            HttpServletRequest request) {
        ReportTarget target = ApiSupport.enumValue(ReportTarget.class, body.targetType(), "targetType");
        ReportReason reason = ApiSupport.enumValue(ReportReason.class, body.reasonCode(), "reasonCode");
        UUID targetId = ApiSupport.uuid(body.targetId(), "targetId");
        boolean[] created = new boolean[1];
        ReportResult[] result = new ReportResult[1];
        idempotency.once(
                user.userId(), "POST", "/community-reports", idempotencyKey, hash(body),
                () -> {
                    result[0] = community.report(viewer(user, authentication), target, targetId, reason, body.description());
                    created[0] = result[0].created();
                    return result[0].report().id();
                });
        // 같은 멱등키의 재응답이면 다시 물어 기존 신고를 받는다(새로 만들지 않는다).
        ReportResult report = result[0] != null
                ? result[0]
                : community.report(viewer(user, authentication), target, targetId, reason, body.description());
        ReportResponse response = new ReportResponse(
                report.report().id(), report.report().targetType(), report.report().targetId(),
                report.report().reason(), report.report().status(), report.report().createdAt());
        return (created[0] ? ResponseEntity.status(201) : ResponseEntity.ok())
                .body(ApiResponses.of(response, request));
    }

    // --- 차단 ---

    @GetMapping("/me/blocks")
    ApiResponse<ApiResponses.Page<BlockResponse>> blocks(
            @AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        return ApiResponses.page(
                community.blocks(user.userId()).stream()
                        .map(block -> new BlockResponse(block.publicProfileId(), block.nickname(), block.createdAt()))
                        .toList(),
                request);
    }

    @PutMapping("/me/blocks/{publicProfileId}")
    ResponseEntity<Void> block(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID publicProfileId) {
        community.block(user.userId(), publicProfileId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/me/blocks/{publicProfileId}")
    ResponseEntity<Void> unblock(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID publicProfileId) {
        community.unblock(user.userId(), publicProfileId);
        return ResponseEntity.noContent().build();
    }

    // --- 라벨 공개 설정 ---

    @GetMapping("/me/badge-preferences")
    ResponseEntity<ApiResponse<BadgePreferenceResponse>> badgePreferences(
            @AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        return preferenceResponse(badges.preference(user.userId()), request);
    }

    /** 전역 공개 여부와 종목별 숨김을 통째로 바꾼다. 끄면 그 즉시 라벨이 응답에서 빠진다. */
    @PutMapping("/me/badge-preferences")
    ResponseEntity<ApiResponse<BadgePreferenceResponse>> updateBadgePreferences(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody BadgePreferenceRequest body,
            HttpServletRequest request) {
        if (body.enabled() == null) {
            throw ApiSupport.invalid("enabled", "공개 여부를 지정해 주세요.");
        }
        List<UUID> hidden = new ArrayList<>();
        if (body.hiddenInstrumentIds() != null) {
            for (String id : body.hiddenInstrumentIds()) {
                UUID instrumentId = ApiSupport.uuid(id, "hiddenInstrumentIds");
                if (instrumentId == null) {
                    throw ApiSupport.invalid("hiddenInstrumentIds", "식별자를 지정해 주세요.");
                }
                hidden.add(instrumentId);
            }
        }
        return preferenceResponse(
                badges.updatePreference(user.userId(), ApiSupport.expectedVersion(ifMatch), body.enabled(), hidden),
                request);
    }

    // --- 내부 ---

    private static ResponseEntity<ApiResponse<BadgePreferenceResponse>> preferenceResponse(
            Preference preference, HttpServletRequest request) {
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(preference.version()))
                .body(ApiResponses.of(BadgePreferenceResponse.of(preference), request));
    }

    /** 운영 권한은 매 요청 DB에서 읽은 권한으로 판정한다(AccountStateFilter가 채운다). */
    private static Viewer viewer(AuthenticatedUser user, Authentication authentication) {
        boolean moderator = authentication != null
                && authentication.getAuthorities().stream().anyMatch(a -> MODERATE.equals(a.getAuthority()));
        return new Viewer(user.userId(), moderator);
    }

    private static Position position(String binding, String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        String[] parts = ApiSupport.decodeCursor(binding, cursor).split("\\|", 2);
        try {
            return new Position(
                    Instant.EPOCH.plus(Long.parseLong(parts[0]), ChronoUnit.MICROS), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw ApiSupport.invalid("cursor", "cursor가 올바르지 않습니다.");
        }
    }

    private static String cursor(String binding, Position next) {
        return next == null
                ? null
                : ApiSupport.encodeCursor(
                        binding, ChronoUnit.MICROS.between(Instant.EPOCH, next.createdAt()) + "|" + next.id());
    }

    private String hash(Object body) {
        return OneTimeTokens.sha256Hex(json.writeValueAsString(body));
    }
}
