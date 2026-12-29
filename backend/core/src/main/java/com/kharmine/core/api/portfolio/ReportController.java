package com.kharmine.core.api.portfolio;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.report.ReportService;
import com.kharmine.common.application.report.ReportService.DraftInput;
import com.kharmine.common.application.report.ReportService.Page;
import com.kharmine.common.application.report.ReportService.ReportMeta;
import com.kharmine.common.application.report.ReportService.ReportView;
import com.kharmine.common.application.report.ReportService.SharedMeta;
import com.kharmine.common.application.report.ReportService.SharedPage;
import com.kharmine.common.application.report.ReportService.SharedView;
import com.kharmine.common.application.report.ReportService.Template;
import com.kharmine.common.application.report.ReportStore.DraftRow;
import com.kharmine.common.application.report.ReportStore.InstrumentRef;
import com.kharmine.common.application.report.ReportStore.ListQuery;
import com.kharmine.common.application.report.ReportStore.Position;
import com.kharmine.common.application.report.ReportStore.ReportRow;
import com.kharmine.common.application.report.ReportStore.ReportStatus;
import com.kharmine.common.application.report.ReportStore.RevisionRow;
import com.kharmine.common.application.report.ReportStore.SharedQuery;
import com.kharmine.common.application.report.ReportStore.Sort;
import com.kharmine.common.application.report.ReportStore.TagMatch;
import com.kharmine.common.application.report.ReportStore.TagRow;
import com.kharmine.common.application.report.ReportStore.Visibility;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.report.TagRules;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import com.kharmine.core.api.portfolio.PortfolioDtos.OutlineResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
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
 * 추가 리포트·태그 (REST_API 2.3). 소유자는 인증 주체에서만 정한다. 남의 리포트·태그는 404이고,
 * 목록 필터에 남의 ID를 넣으면 결과가 0건이다(존재 여부를 알려 주지 않는다).
 * 남의 것은 작성자가 공개한 것만 {@code /shared-reports}로 본다(ADR 0029).
 * 목록은 저장소(S3)를 읽지 않고, 어떤 응답에도 시세·평가는 없다.
 */
@RestController
@RequestMapping("/api/v1")
class ReportController {

    private static final int MAX_FILTER_TAGS = 10;
    private static final int MAX_SEARCH_LENGTH = 120;

    // --- 요청·응답 형태 ---

    record CreateRequest(String template, List<String> tags, List<String> instrumentIds) {
    }

    record DraftRequest(Integer baseRevisionNumber, String reportTitle, String reportSummary, String bodyMarkdown) {
    }

    record SharedTagResponse(String name, int reportCount) {
    }

    record RenameTagRequest(String name) {
    }

    record TagResponse(UUID tagId, String name, Integer reportCount, Integer version) {

        static TagResponse brief(TagRow tag) {
            return new TagResponse(tag.id(), tag.displayName(), null, null);
        }

        static TagResponse full(TagRow tag) {
            return new TagResponse(tag.id(), tag.displayName(), tag.reportCount(), tag.version());
        }
    }

    record InstrumentResponse(UUID instrumentId, String symbol, String name, String market) {

        static InstrumentResponse of(InstrumentRef ref) {
            return new InstrumentResponse(ref.instrumentId(), ref.symbol(), ref.name(), ref.market());
        }
    }

    /** 목록 항목. 본문·목차는 없다. */
    record ReportItem(
            UUID reportId,
            UUID portfolioId,
            String portfolioName,
            String title,
            String summary,
            List<TagResponse> tags,
            List<InstrumentResponse> instruments,
            Integer latestRevisionNumber,
            Instant latestPublishedAt,
            Integer planVersionNumberAtPublish,
            boolean hasUnpublishedDraft,
            ReportStatus status,
            Visibility visibility,
            boolean hiddenByOperator,
            Instant updatedAt,
            int version) {

        static ReportItem of(ReportMeta meta) {
            ReportRow report = meta.report();
            return new ReportItem(
                    report.id(), report.portfolioId(), report.portfolioName(),
                    // 발행본이 없으면 초안 제목을 보여 준다(없으면 빈 문자열).
                    report.latestTitle() != null ? report.latestTitle() : report.sortTitle(),
                    report.latestSummary(), meta.tags().stream().map(TagResponse::brief).toList(),
                    meta.instruments().stream().map(InstrumentResponse::of).toList(), report.latestRevisionNo(),
                    report.latestPublishedAt(), report.planVersionNoAtPublish(), report.hasUnpublishedDraft(),
                    report.status(), report.visibility(), report.hiddenByOperator(),
                    report.updatedAt(), report.version());
        }
    }

    record AuthorResponse(UUID publicProfileId, String nickname) {
    }

    /**
     * 공개 리포트의 목록 항목. 남에게 보이는 것은 이것과 최신 발행본 본문뿐이다. 포트폴리오 ID·계획·초안·보유·금액은 없고,
     * 태그도 이름만 준다(태그 ID는 작성자 것이다).
     */
    record SharedReportItem(
            UUID reportId,
            String title,
            String summary,
            String portfolioName,
            AuthorResponse author,
            boolean mine,
            List<String> tags,
            List<InstrumentResponse> instruments,
            Instant publishedAt) {

        static SharedReportItem of(SharedMeta meta) {
            ReportRow report = meta.row().report();
            return new SharedReportItem(
                    report.id(), report.latestTitle(), report.latestSummary(), report.portfolioName(),
                    new AuthorResponse(meta.row().authorProfileId(), meta.row().authorNickname()), meta.mine(),
                    meta.tags().stream().map(TagRow::displayName).toList(),
                    meta.instruments().stream().map(InstrumentResponse::of).toList(), report.latestPublishedAt());
        }
    }

    record SharedReportListResponse(List<SharedReportItem> items, String nextCursor, String prevCursor) {
    }

    record SharedReportResponse(
            SharedReportItem report, String bodyMarkdown, List<OutlineResponse> outline, int readingMinutes) {
    }

    /** 현재 계획의 투자 논리 요약(목록 맨 위 고정 카드). */
    record PinnedThesis(
            UUID portfolioId, int versionNumber, String title, String summary, Instant effectiveFrom,
            int readingMinutes) {
    }

    record ReportListResponse(PinnedThesis pinned, List<ReportItem> items, String nextCursor, String prevCursor) {
    }

    /** 발행본 읽기 모델. 투자 논리 리포트와 같은 틀이고 목표 표 대신 태그·관련 종목이 있다. */
    record RevisionResponse(
            int revisionNumber,
            Instant publishedAt,
            String title,
            String summary,
            String bodyMarkdown,
            List<OutlineResponse> outline,
            int readingMinutes,
            Integer planVersionNumberAtPublish,
            Integer previousRevisionNumber,
            Integer nextRevisionNumber) {
    }

    record ReportDetailResponse(ReportItem report, RevisionResponse latestRevision) {
    }

    record RevisionItem(
            int revisionNumber, Instant publishedAt, String title, String summary, int readingMinutes,
            Integer planVersionNumberAtPublish) {

        static RevisionItem of(RevisionRow revision) {
            return new RevisionItem(
                    revision.revisionNo(), revision.createdAt(), revision.title(), revision.summary(),
                    revision.readingMinutes(), revision.planVersionNo());
        }
    }

    record DraftResponse(
            int version, Integer baseRevisionNumber, String reportTitle, String reportSummary, String bodyMarkdown,
            boolean aiWritten, Instant updatedAt) {

        static DraftResponse of(DraftRow draft) {
            return new DraftResponse(
                    draft.version(), draft.baseRevisionNo(), draft.title(), draft.summary(), draft.bodyMarkdown(),
                    draft.aiWritten(), draft.updatedAt());
        }
    }

    record PublishedResponse(UUID reportId, int revisionNumber, Instant publishedAt, Integer planVersionNumberAtPublish) {
    }

    private final ReportService reports;
    private final PortfolioService portfolios;
    private final PlanService plans;
    private final Idempotency idempotency;
    private final JsonMapper json;

    ReportController(
            ReportService reports, PortfolioService portfolios, PlanService plans, Idempotency idempotency,
            JsonMapper json) {
        this.reports = reports;
        this.portfolios = portfolios;
        this.plans = plans;
        this.idempotency = idempotency;
        this.json = json;
    }

    // --- 목록 ---

    /** 포트폴리오 리포트 목록. 첫 쪽에만 현재 계획의 투자 논리를 고정 카드로 넣는다. */
    @GetMapping("/portfolios/{portfolioId}/reports")
    ResponseEntity<ApiResponse<ReportListResponse>> listOfPortfolio(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestParam(name = "tag", required = false) List<String> tags,
            @RequestParam(required = false) String tagMatch,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        PortfolioRow portfolio = portfolios.row(user.userId(), portfolioId);
        ReportListResponse list = list(
                user.userId(), "portfolio:" + portfolioId, List.of(portfolioId), tags, tagMatch, instrumentId, status,
                sort, limit, cursor);
        PinnedThesis pinned = null;
        if (cursor == null || cursor.isBlank()) {
            PlanVersionRow plan = plans.currentPlan(portfolio);
            if (plan != null) {
                pinned = new PinnedThesis(
                        portfolioId, plan.versionNo(), plan.reportTitle(), plan.reportSummary(), plan.effectiveFrom(),
                        plan.readingMinutes());
            }
        }
        return listResponse(new ReportListResponse(pinned, list.items(), list.nextCursor(), list.prevCursor()), request);
    }

    /** 내 모든 포트폴리오의 추가 리포트. */
    @GetMapping("/reports")
    ResponseEntity<ApiResponse<ReportListResponse>> listAll(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(name = "portfolioId", required = false) List<String> portfolioIds,
            @RequestParam(name = "tag", required = false) List<String> tags,
            @RequestParam(required = false) String tagMatch,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        List<UUID> portfolioFilter = null;
        if (portfolioIds != null && !portfolioIds.isEmpty()) {
            portfolioFilter = new ArrayList<>(new TreeSet<>(uuids(portfolioIds, "portfolioId")));
        }
        return listResponse(
                list(user.userId(), "all:" + portfolioFilter, portfolioFilter, tags, tagMatch, instrumentId, status,
                        sort, limit, cursor),
                request);
    }

    private ReportListResponse list(
            UUID userId, String scope, List<UUID> portfolioFilter, List<String> tags, String tagMatch,
            String instrumentId, String status, String sort, Integer limit, String cursor) {
        List<UUID> tagIds = tags == null ? List.of() : new ArrayList<>(new TreeSet<>(uuids(tags, "tag")));
        if (tagIds.size() > MAX_FILTER_TAGS) {
            throw ApiSupport.invalid("tag", "태그 필터는 " + MAX_FILTER_TAGS + "개까지 쓸 수 있습니다.");
        }
        TagMatch match = tagMatch == null || tagMatch.isBlank()
                ? TagMatch.ALL
                : ApiSupport.enumValue(TagMatch.class, tagMatch, "tagMatch");
        ReportStatus reportStatus = status == null || status.isBlank()
                ? ReportStatus.ACTIVE
                : ApiSupport.enumValue(ReportStatus.class, status, "status");
        if (reportStatus == ReportStatus.DELETED) {
            throw ApiSupport.invalid("status", "status는 ACTIVE 또는 ARCHIVED여야 합니다.");
        }
        Sort order = sort(sort);
        int size = pageSize(limit);
        UUID instrument = ApiSupport.uuid(instrumentId, "instrumentId");
        ListQuery query = new ListQuery(userId, portfolioFilter, reportStatus, tagIds, match, instrument, order);

        // cursor는 필터·정렬·limit·인증 주체에 묶인다. 다른 조건에 쓰면 400.
        String binding = String.join(
                "|", userId.toString(), scope, tagIds.toString(), match.name(), String.valueOf(instrument),
                reportStatus.name(), order.name(), Integer.toString(size));
        Start start = start(binding, order, cursor);
        Page page = reports.list(query, start.from(), start.backwards(), size);
        return new ReportListResponse(
                null, page.items().stream().map(ReportItem::of).toList(),
                nextCursor(binding, order, page.hasAfter(), page.last()),
                previousCursor(binding, order, start, page.hasBefore(), page.first()));
    }

    // --- 공개 리포트 ---

    /** 회원들이 공개한 추가 리포트(내가 공개한 것 포함). 차단한 작성자의 것은 빠진다. */
    @GetMapping("/shared-reports")
    ResponseEntity<ApiResponse<SharedReportListResponse>> shared(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false, name = "q") String title,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        Sort order = sort(sort);
        if (order == Sort.UPDATED_DESC) {
            throw ApiSupport.invalid("sort", "sort는 -publishedAt, title 중 하나여야 합니다.");
        }
        int size = pageSize(limit);
        String titleText = searchText(title, "q");
        String tagText = searchText(tag, "tag");
        String normalizedTag = tagText == null ? null : searchText(TagRules.normalizedSearch(tagText), "tag");
        UUID instrument = ApiSupport.uuid(instrumentId, "instrumentId");
        String binding = hash(Arrays.asList(
                user.userId().toString(), "shared", titleText, normalizedTag, String.valueOf(instrument), order.name(),
                size));
        Start start = start(binding, order, cursor);
        SharedPage page = reports.shared(
                new SharedQuery(user.userId(), titleText, normalizedTag, instrument, order), start.from(),
                start.backwards(), size);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(
                        new SharedReportListResponse(
                                page.items().stream().map(SharedReportItem::of).toList(),
                                nextCursor(binding, order, page.hasAfter(), page.last()),
                                previousCursor(binding, order, start, page.hasBefore(), page.first())),
                        request));
    }

    /** 태그 자동 완성: 볼 수 있는 공개 리포트의 태그, 많이 쓰인 순 10개. {@code q}가 없으면 가장 많이 쓰인 태그. */
    @GetMapping("/shared-report-tags")
    ApiResponse<ApiResponses.Page<SharedTagResponse>> sharedTags(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false, name = "q") String query,
            HttpServletRequest request) {
        return ApiResponses.page(
                reports.sharedTags(user.userId(), query).stream()
                        .map(tag -> new SharedTagResponse(tag.name(), tag.count()))
                        .toList(),
                request);
    }

    /** 공개 리포트의 최신 발행본. 비공개·보관·삭제·차단한 작성자의 것은 모두 404다. */
    @GetMapping("/shared-reports/{reportId}")
    ResponseEntity<ApiResponse<SharedReportResponse>> sharedReport(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID reportId, HttpServletRequest request) {
        SharedView view = reports.sharedView(user.userId(), reportId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(
                        new SharedReportResponse(
                                SharedReportItem.of(view.meta()), view.bodyMarkdown(),
                                OutlineResponse.list(view.outline()), view.revision().readingMinutes()),
                        request));
    }

    // --- 리포트 ---

    @PostMapping("/portfolios/{portfolioId}/reports")
    ResponseEntity<ApiResponse<ReportDetailResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody CreateRequest body,
            HttpServletRequest request) {
        Template template = body.template() == null || body.template().isBlank()
                ? Template.BLANK
                : ApiSupport.enumValue(Template.class, body.template(), "template");
        List<UUID> instruments = body.instrumentIds() == null ? List.of() : uuids(body.instrumentIds(), "instrumentIds");
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/portfolios/" + portfolioId + "/reports", idempotencyKey, hash(body),
                () -> reports.create(user.userId(), portfolioId, template, body.tags(), instruments));
        ReportMeta meta = reports.meta(user.userId(), outcome.resourceId());
        return ResponseEntity.created(URI.create("/api/v1/reports/" + meta.report().id()))
                .eTag(ApiSupport.etag(meta.report().version()))
                .body(ApiResponses.of(new ReportDetailResponse(ReportItem.of(meta), null), request));
    }

    /** 메타 + 최신 발행본(또는 {@code ?revision=N}). 발행본이 없으면 latestRevision이 null이다. */
    @GetMapping("/reports/{reportId}")
    ResponseEntity<ApiResponse<ReportDetailResponse>> get(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID reportId,
            @RequestParam(required = false) Integer revision,
            HttpServletRequest request) {
        ReportView view = reports.view(user.userId(), reportId, revision);
        RevisionResponse latest = null;
        if (view.revision() != null) {
            RevisionRow row = view.revision();
            latest = new RevisionResponse(
                    row.revisionNo(), row.createdAt(), row.title(), row.summary(), view.bodyMarkdown(),
                    OutlineResponse.list(view.outline()), row.readingMinutes(), row.planVersionNo(),
                    view.previousRevisionNumber(), view.nextRevisionNumber());
        }
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(view.meta().report().version()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(new ReportDetailResponse(ReportItem.of(view.meta()), latest), request));
    }

    /** 태그(전체 교체)·관련 종목·보관 상태·공개 범위 변경. 리비전을 만들지 않는다. */
    @PatchMapping(
            value = "/reports/{reportId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<ReportDetailResponse>> update(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID reportId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody Map<String, Object> changes,
            HttpServletRequest request) {
        int expectedVersion = ApiSupport.expectedVersion(ifMatch);
        for (String key : changes.keySet()) {
            if (!List.of("tags", "instrumentIds", "status", "visibility").contains(key)) {
                throw ApiSupport.invalid(key, "바꿀 수 없는 항목입니다.");
            }
        }
        List<String> tags = changes.containsKey("tags") ? strings(changes.get("tags"), "tags") : null;
        List<UUID> instruments = changes.containsKey("instrumentIds")
                ? uuids(strings(changes.get("instrumentIds"), "instrumentIds"), "instrumentIds")
                : null;
        ReportStatus status = null;
        if (changes.containsKey("status")) {
            Object value = changes.get("status");
            status = ApiSupport.enumValue(ReportStatus.class, value instanceof String text ? text : "?", "status");
        }
        Visibility visibility = null;
        if (changes.containsKey("visibility")) {
            Object value = changes.get("visibility");
            visibility = ApiSupport.enumValue(Visibility.class, value instanceof String text ? text : "?", "visibility");
        }
        reports.update(user.userId(), reportId, expectedVersion, tags, instruments, status, visibility);
        ReportMeta meta = reports.meta(user.userId(), reportId);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(meta.report().version()))
                .body(ApiResponses.of(new ReportDetailResponse(ReportItem.of(meta), null), request));
    }

    @DeleteMapping("/reports/{reportId}")
    ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID reportId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        reports.delete(user.userId(), reportId, ApiSupport.expectedVersion(ifMatch));
        return ResponseEntity.noContent().build();
    }

    // --- 초안·발행 ---

    @GetMapping("/reports/{reportId}/draft")
    ResponseEntity<ApiResponse<DraftResponse>> draft(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID reportId, HttpServletRequest request) {
        return draftResponse(reports.draft(user.userId(), reportId), request);
    }

    @PutMapping("/reports/{reportId}/draft")
    ResponseEntity<ApiResponse<DraftResponse>> saveDraft(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID reportId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody DraftRequest body,
            HttpServletRequest request) {
        DraftInput input = new DraftInput(
                body.baseRevisionNumber(), body.reportTitle(), body.reportSummary(), body.bodyMarkdown());
        return draftResponse(
                reports.saveDraft(user.userId(), reportId, PortfolioController.draftVersion(ifMatch), input), request);
    }

    /** 발행: 본문을 저장소에 올린 뒤 불변 리비전을 만든다. If-Match는 초안의 ETag다. */
    @PostMapping("/reports/{reportId}/revisions")
    ResponseEntity<ApiResponse<PublishedResponse>> publish(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID reportId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest request) {
        int draftVersion = PortfolioController.draftVersion(ifMatch);
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/reports/" + reportId + "/revisions", idempotencyKey,
                hash(Map.of("draftVersion", draftVersion)),
                () -> reports.publish(user.userId(), reportId, draftVersion).id());
        // 결과 ID로 다시 찾는다(재응답 포함). 소유권도 다시 검사된다.
        RevisionRow revision = reports.revisions(user.userId(), reportId, null, 1_000).stream()
                .filter(row -> row.id().equals(outcome.resourceId()))
                .findFirst()
                .orElseThrow();
        return ResponseEntity.created(
                        URI.create("/api/v1/reports/" + reportId + "?revision=" + revision.revisionNo()))
                .body(ApiResponses.of(
                        new PublishedResponse(
                                reportId, revision.revisionNo(), revision.createdAt(), revision.planVersionNo()),
                        request));
    }

    /** 리비전 목록(본문 없음). 최근 것부터, cursor는 마지막으로 본 리비전 번호다. */
    @GetMapping("/reports/{reportId}/revisions")
    ApiResponse<ApiResponses.Page<RevisionItem>> revisions(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID reportId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        int size = ApiSupport.limit(limit);
        String binding = user.userId() + "|revisions|" + reportId + "|" + size;
        Integer before = null;
        if (cursor != null && !cursor.isBlank()) {
            try {
                before = Integer.parseInt(ApiSupport.decodeCursor(binding, cursor));
            } catch (NumberFormatException e) {
                throw ApiSupport.invalid("cursor", "cursor가 올바르지 않습니다.");
            }
        }
        List<RevisionRow> rows = reports.revisions(user.userId(), reportId, before, size + 1);
        boolean more = rows.size() > size;
        List<RevisionRow> page = more ? rows.subList(0, size) : rows;
        String next = more
                ? ApiSupport.encodeCursor(binding, Integer.toString(page.get(page.size() - 1).revisionNo()))
                : null;
        return ApiResponses.of(
                new ApiResponses.Page<>(page.stream().map(RevisionItem::of).toList(), next), request);
    }

    // --- 태그 ---

    /** 내 태그. {@code q}는 접두 일치(자동 완성). 사용 횟수 많은 순, 같으면 이름순. */
    @GetMapping("/report-tags")
    ApiResponse<ApiResponses.Page<TagResponse>> tags(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false, name = "q") String query,
            HttpServletRequest request) {
        return ApiResponses.page(
                reports.tags(user.userId(), query).stream().map(TagResponse::full).toList(), request);
    }

    @PatchMapping(
            value = "/report-tags/{tagId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<TagResponse>> renameTag(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID tagId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody RenameTagRequest body,
            HttpServletRequest request) {
        TagRow renamed = reports.renameTag(user.userId(), tagId, ApiSupport.expectedVersion(ifMatch), body.name());
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(renamed.version()))
                .body(ApiResponses.of(new TagResponse(renamed.id(), renamed.displayName(), null, renamed.version()),
                        request));
    }

    @DeleteMapping("/report-tags/{tagId}")
    ResponseEntity<Void> deleteTag(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID tagId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        reports.deleteTag(user.userId(), tagId, ApiSupport.expectedVersion(ifMatch));
        return ResponseEntity.noContent().build();
    }

    // --- 내부 ---

    private static ResponseEntity<ApiResponse<ReportListResponse>> listResponse(
            ReportListResponse body, HttpServletRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(body, request));
    }

    private static ResponseEntity<ApiResponse<DraftResponse>> draftResponse(DraftRow draft, HttpServletRequest request) {
        return ResponseEntity.ok()
                .eTag(PortfolioController.draftEtag(draft.version()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(DraftResponse.of(draft), request));
    }

    private static Sort sort(String value) {
        if (value == null || value.isBlank() || value.equals("-publishedAt")) {
            return Sort.PUBLISHED_DESC;
        }
        return switch (value) {
            case "-updatedAt" -> Sort.UPDATED_DESC;
            case "title" -> Sort.TITLE_ASC;
            default -> throw ApiSupport.invalid("sort", "sort는 -publishedAt, -updatedAt, title 중 하나여야 합니다.");
        };
    }

    private static int pageSize(Integer limit) {
        if (limit == null) {
            return 20;
        }
        if (limit != 10 && limit != 20 && limit != 50) {
            throw ApiSupport.invalid("limit", "limit은 10, 20, 50 중 하나여야 합니다.");
        }
        return limit;
    }

    private static String searchText(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        if (text.codePointCount(0, text.length()) > MAX_SEARCH_LENGTH) {
            throw ApiSupport.invalid(field, "검색어는 " + MAX_SEARCH_LENGTH + "자까지 쓸 수 있습니다.");
        }
        return text;
    }

    /** 읽기 시작할 위치. {@code from}이 null이면 첫 쪽이다. */
    private record Start(Position from, boolean backwards) {
    }

    private static Start start(String binding, Sort sort, String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return new Start(null, false);
        }
        String[] parts = ApiSupport.decodeCursor(binding, cursor).split("\\|", 3);
        if (parts.length != 3 || !(parts[0].equals("N") || parts[0].equals("P"))) {
            throw ApiSupport.invalid("cursor", "cursor가 올바르지 않습니다.");
        }
        return new Start(decodePosition(sort, parts[1], parts[2]), parts[0].equals("P"));
    }

    private static String nextCursor(String binding, Sort sort, boolean hasAfter, Position last) {
        return hasAfter ? ApiSupport.encodeCursor(binding, "N|" + encodePosition(sort, last)) : null;
    }

    private static String previousCursor(String binding, Sort sort, Start start, boolean hasBefore, Position first) {
        // 첫 쪽이면 이전 쪽이 없다.
        return start.from() != null && hasBefore
                ? ApiSupport.encodeCursor(binding, "P|" + encodePosition(sort, first))
                : null;
    }

    /** 위치: 정렬 키 + id. 시각은 마이크로초(저장 정밀도), 제목은 Base64로 담는다. */
    private static String encodePosition(Sort sort, Position position) {
        String key = sort == Sort.TITLE_ASC
                ? Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(position.title().getBytes(StandardCharsets.UTF_8))
                : Long.toString(ChronoUnit.MICROS.between(Instant.EPOCH, position.time()));
        return key + "|" + position.id();
    }

    private static Position decodePosition(Sort sort, String key, String id) {
        try {
            UUID reportId = UUID.fromString(id);
            if (sort == Sort.TITLE_ASC) {
                return new Position(
                        null, new String(Base64.getUrlDecoder().decode(key), StandardCharsets.UTF_8), reportId);
            }
            return new Position(Instant.EPOCH.plus(Long.parseLong(key), ChronoUnit.MICROS), null, reportId);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw ApiSupport.invalid("cursor", "cursor가 올바르지 않습니다.");
        }
    }

    private static List<UUID> uuids(List<String> values, String field) {
        List<UUID> ids = new ArrayList<>();
        for (String value : values) {
            UUID id = ApiSupport.uuid(value, field);
            if (id == null) {
                throw ApiSupport.invalid(field, "식별자를 지정해 주세요.");
            }
            ids.add(id);
        }
        return ids;
    }

    private static List<String> strings(Object value, String field) {
        if (!(value instanceof List<?> list)) {
            throw ApiSupport.invalid(field, "목록으로 보내 주세요.");
        }
        List<String> result = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof String text)) {
                throw ApiSupport.invalid(field, "글자로 보내 주세요.");
            }
            result.add(text);
        }
        return result;
    }

    private String hash(Object body) {
        return OneTimeTokens.sha256Hex(json.writeValueAsString(body));
    }
}
