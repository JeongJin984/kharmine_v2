package com.kharmine.mcp.tools;

import com.kharmine.common.application.report.ReportService;
import com.kharmine.common.application.report.ReportService.DraftInput;
import com.kharmine.common.application.report.ReportService.Page;
import com.kharmine.common.application.report.ReportService.ReportMeta;
import com.kharmine.common.application.report.ReportService.Template;
import com.kharmine.common.application.report.ReportStore.DraftRow;
import com.kharmine.common.application.report.ReportStore.ListQuery;
import com.kharmine.common.application.report.ReportStore.Position;
import com.kharmine.common.application.report.ReportStore.ReportRow;
import com.kharmine.common.application.report.ReportStore.ReportStatus;
import com.kharmine.common.application.report.ReportStore.Sort;
import com.kharmine.common.application.report.ReportStore.TagMatch;
import com.kharmine.common.application.report.ReportStore.Visibility;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.mcp.scope.VirtualScope;
import com.kharmine.mcp.tools.Tool.Effect;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 가상 포트폴리오의 추가 리포트. 발행과 공개는 없고, 공개 중인 리포트에서 바로 남에게 보이는 것은 바꾸지 못한다. */
@Component
class ReportTools implements Tool.Group {

    private static final Set<String> READ = Set.of("portfolio:read:own");
    private static final Set<String> WRITE = Set.of("portfolio:write:own");
    private static final String TEXTS = """
            "reportTitle":{"type":"string","maxLength":120},
            "reportSummary":{"type":"string","maxLength":300},
            "bodyMarkdown":{"type":"string","maxLength":50000,"description":"본문(Markdown)"}""";
    private static final String LABELS = """
            "tags":{"type":"array","items":{"type":"string"},"description":"태그 이름. 보내면 전체를 바꾼다"},
            "instrumentIds":{"type":"array","items":%s,"description":"관련 종목. 보내면 전체를 바꾼다"}"""
            .formatted(ToolSupport.ID);

    private final VirtualScope scope;
    private final ReportService reports;
    private final Idempotency idempotency;
    private final ToolSupport support;

    ReportTools(VirtualScope scope, ReportService reports, Idempotency idempotency, ToolSupport support) {
        this.scope = scope;
        this.reports = reports;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Override
    public List<Tool> tools() {
        return List.of(
                new Tool("list_reports", "리포트 목록", Effect.READ, READ, """
                        가상 포트폴리오의 추가 리포트를 최근에 고친 것부터 본다. 투자 논리는 get_portfolio_plan으로 본다.""", """
                        {"type":"object","additionalProperties":false,"properties":{
                          "portfolioId":%s,
                          "status":{"type":"string","enum":["ACTIVE","ARCHIVED"],"description":"기본 ACTIVE"},
                          "limit":{"type":"integer","minimum":1,"maximum":100},
                          "cursor":{"type":"string","description":"앞 응답의 nextCursor"}}}""".formatted(ToolSupport.ID),
                        this::list),
                new Tool("get_report", "리포트 보기", Effect.READ, READ, """
                        추가 리포트 하나의 정보와 초안 본문을 본다. 발행한 뒤에는 초안이 발행본과 같은 내용에서 이어진다.""", """
                        {"type":"object","additionalProperties":false,"required":["reportId"],"properties":{
                          "reportId":%s}}""".formatted(ToolSupport.ID),
                        this::get),
                new Tool("create_report", "리포트 초안 만들기", Effect.ADD, WRITE, """
                        가상 포트폴리오에 추가 리포트의 초안을 만든다. 발행은 사용자가 화면에서 한다.""", """
                        {"type":"object","additionalProperties":false,"required":["requestKey","portfolioId"],"properties":{
                          "requestKey":%s,"portfolioId":%s,
                          %s,
                          %s}}""".formatted(ToolSupport.REQUEST_KEY, ToolSupport.ID, TEXTS, LABELS),
                        this::create),
                new Tool("save_report_draft", "리포트 초안 저장", Effect.CHANGE, WRITE, """
                        추가 리포트의 초안을 고친다. 보내지 않은 항목은 그대로 둔다. 발행되지 않는다.""", """
                        {"type":"object","additionalProperties":false,"required":["reportId","draftVersion"],"properties":{
                          "reportId":%s,
                          "draftVersion":{"type":"integer","description":"마지막으로 읽은 초안 버전. 그 사이 바뀌었으면 저장하지 않는다"},
                          %s}}""".formatted(ToolSupport.ID, TEXTS),
                        this::saveDraft),
                new Tool("update_report", "리포트 정보 고치기", Effect.CHANGE, WRITE, """
                        추가 리포트의 태그·관련 종목을 바꾸거나 보관(ARCHIVED)·보관 해제(ACTIVE)한다. 보관하면 비공개가 된다. \
                        다른 회원에게 공개 중인 리포트의 태그·종목은 사용자가 화면에서 바꿔야 한다.""", """
                        {"type":"object","additionalProperties":false,"required":["reportId","version"],"properties":{
                          "reportId":%s,"version":%s,
                          "status":{"type":"string","enum":["ACTIVE","ARCHIVED"]},
                          %s}}""".formatted(ToolSupport.ID, ToolSupport.VERSION, LABELS),
                        this::update),
                new Tool("delete_report", "리포트 지우기", Effect.CHANGE, WRITE, """
                        추가 리포트를 발행본까지 모두 지운다. 되돌릴 수 없으므로 먼저 제목을 보여 주고 사용자에게 확인받는다. \
                        숨기기만 하려면 update_report로 보관한다.""", """
                        {"type":"object","additionalProperties":false,"required":["reportId","version"],"properties":{
                          "reportId":%s,"version":%s}}""".formatted(ToolSupport.ID, ToolSupport.VERSION),
                        this::delete));
    }

    // --- 읽기 ---

    private ObjectNode list(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "portfolioId", "status", "limit", "cursor");
        ReportStatus wanted = args.choice("status", ReportStatus.class);
        if (wanted == ReportStatus.DELETED) {
            throw Arguments.invalid("status", "ACTIVE 또는 ARCHIVED여야 합니다.");
        }
        int limit = ToolSupport.limit(args);
        Position from = args.has("cursor") ? position(ToolSupport.cursorParts(args, 2)) : null;
        Page page = scope.read(() -> {
            // 포트폴리오를 비워 "전체"로 묻지 않는다. 언제나 볼 수 있는 것의 목록으로 묻는다.
            List<UUID> portfolioIds = args.has("portfolioId")
                    ? List.of(scope.portfolio(userId, args.requiredId("portfolioId")).id())
                    : scope.portfolios(userId).stream().map(PortfolioRow::id).toList();
            return reports.list(
                    new ListQuery(
                            userId, portfolioIds, wanted == null ? ReportStatus.ACTIVE : wanted, List.of(),
                            TagMatch.ALL, null, Sort.UPDATED_DESC),
                    from, false, limit);
        });
        ObjectNode result = support.object();
        ArrayNode items = result.putArray("reports");
        page.items().forEach(meta -> items.add(report(meta)));
        if (page.hasAfter()) {
            result.put("nextCursor", ToolSupport.cursor(page.last().time(), page.last().id()));
        }
        return result;
    }

    private static Position position(String[] parts) {
        try {
            return new Position(Instant.parse(parts[0]), null, UUID.fromString(parts[1]));
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw ToolSupport.badCursor();
        }
    }

    private ObjectNode get(UUID userId, JsonNode arguments) {
        return detail(userId, Arguments.of(arguments, "reportId").requiredId("reportId"));
    }

    private ObjectNode detail(UUID userId, UUID reportId) {
        return scope.read(() -> {
            ObjectNode result = report(scope.report(userId, reportId));
            DraftRow draft = reports.draft(userId, reportId);
            result.putObject("draft")
                    .put("draftVersion", draft.version())
                    .put("reportTitle", draft.title())
                    .put("reportSummary", draft.summary())
                    .put("bodyMarkdown", draft.bodyMarkdown());
            return result;
        });
    }

    private ObjectNode report(ReportMeta meta) {
        ReportRow row = meta.report();
        ObjectNode node = support.object()
                .put("reportId", row.id().toString())
                .put("version", row.version())
                .put("portfolioId", row.portfolioId().toString())
                .put("portfolioName", row.portfolioName())
                .put("title", row.sortTitle())
                .put("status", row.status().name())
                .put("publicToMembers", row.visibility() == Visibility.PUBLIC)
                .put("latestRevisionNumber", row.latestRevisionNo())
                .put("latestPublishedAt", ToolSupport.text(row.latestPublishedAt()))
                .put("hasUnpublishedDraft", row.hasUnpublishedDraft())
                .put("updatedAt", row.updatedAt().toString())
                .put("url", support.url("/portfolios/" + row.portfolioId() + "/reports/" + row.id() + "/edit"));
        ArrayNode tags = node.putArray("tags");
        meta.tags().forEach(tag -> tags.add(tag.displayName()));
        ArrayNode instruments = node.putArray("instruments");
        meta.instruments().forEach(item -> instruments.addObject()
                .put("instrumentId", item.instrumentId().toString())
                .put("symbol", item.symbol())
                .put("name", item.name()));
        return node;
    }

    // --- 쓰기 ---

    private ObjectNode create(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "requestKey", "portfolioId", "reportTitle", "reportSummary",
                "bodyMarkdown", "tags", "instrumentIds");
        String requestKey = ToolSupport.requestKey(args);
        UUID portfolioId = scope.portfolio(userId, args.requiredId("portfolioId")).id();
        List<String> tags = args.texts("tags");
        List<UUID> instruments = args.ids("instrumentIds");
        DraftInput draft = new DraftInput(
                null, args.text("reportTitle"), args.text("reportSummary"), args.text("bodyMarkdown"));
        Idempotency.Outcome outcome = scope.write(userId, List.of(), List.of(portfolioId),
                () -> idempotency.once(userId, "MCP", "create_report", requestKey, support.hash(arguments), () -> {
                    UUID reportId = reports.create(
                            userId, portfolioId, Template.BLANK, tags == null ? List.of() : tags,
                            instruments == null ? List.of() : instruments);
                    reports.saveDraft(userId, reportId, 0, draft, true);
                    return reportId;
                }));
        return detail(userId, outcome.resourceId()).put("alreadyCreated", outcome.replayed());
    }

    private ObjectNode saveDraft(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(
                arguments, "reportId", "draftVersion", "reportTitle", "reportSummary", "bodyMarkdown");
        int version = args.requiredInt("draftVersion");
        return change(userId, args, reportId -> () -> {
            // 저장은 draftVersion이 지금 버전일 때만 되므로, 그대로 두는 값은 여기서 읽은 것과 같다.
            DraftRow current = reports.draft(userId, reportId);
            return reports.saveDraft(userId, reportId, version, new DraftInput(
                    null,
                    args.has("reportTitle") ? args.text("reportTitle") : current.title(),
                    args.has("reportSummary") ? args.text("reportSummary") : current.summary(),
                    args.has("bodyMarkdown") ? args.text("bodyMarkdown") : current.bodyMarkdown()), true);
        });
    }

    private ObjectNode update(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "reportId", "version", "status", "tags", "instrumentIds");
        int version = args.requiredInt("version");
        ReportStatus status = args.choice("status", ReportStatus.class);
        List<String> tags = args.texts("tags");
        List<UUID> instruments = args.ids("instrumentIds");
        AccountTools.requireSomething(status == null && tags == null && instruments == null);
        return change(userId, args, reportId -> () -> {
            if ((tags != null || instruments != null)
                    && reports.meta(userId, reportId).report().visibility() == Visibility.PUBLIC) {
                throw Arguments.invalid("tags",
                        "다른 회원에게 공개 중인 리포트라 AI가 태그와 종목을 바꿀 수 없습니다. 사용자가 화면에서 바꿔야 합니다.");
            }
            reports.update(userId, reportId, version, tags, instruments, status, null);
            return null;
        });
    }

    private ObjectNode delete(UUID userId, JsonNode arguments) {
        Arguments args = Arguments.of(arguments, "reportId", "version");
        int version = args.requiredInt("version");
        ReportRow report = scope.report(userId, args.requiredId("reportId")).report();
        return scope.write(userId, List.of(), List.of(report.portfolioId()), () -> {
            reports.delete(userId, report.id(), version);
            return support.object().put("deleted", true);
        });
    }

    private ObjectNode change(
            UUID userId, Arguments args, java.util.function.Function<UUID, Supplier<Object>> action) {
        ReportRow report = scope.report(userId, args.requiredId("reportId")).report();
        scope.write(userId, List.of(), List.of(report.portfolioId()), action.apply(report.id()));
        return detail(userId, report.id());
    }
}
