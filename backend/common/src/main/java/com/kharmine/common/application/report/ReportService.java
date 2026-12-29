package com.kharmine.common.application.report;

import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioStatus;
import com.kharmine.common.application.report.ReportObjects.Reserved;
import com.kharmine.common.application.report.ReportStore.DraftRow;
import com.kharmine.common.application.report.ReportStore.InstrumentRef;
import com.kharmine.common.application.report.ReportStore.ListQuery;
import com.kharmine.common.application.report.ReportStore.Position;
import com.kharmine.common.application.report.ReportStore.ReportRow;
import com.kharmine.common.application.report.ReportStore.ReportStatus;
import com.kharmine.common.application.report.ReportStore.RevisionRow;
import com.kharmine.common.application.report.ReportStore.SharedQuery;
import com.kharmine.common.application.report.ReportStore.SharedRow;
import com.kharmine.common.application.report.ReportStore.Sort;
import com.kharmine.common.application.report.ReportStore.TagRow;
import com.kharmine.common.application.report.ReportStore.Visibility;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.UserAccount;
import com.kharmine.common.domain.report.ReportRules;
import com.kharmine.common.domain.report.ReportRules.OutlineEntry;
import com.kharmine.common.domain.report.TagRules;
import com.kharmine.common.domain.report.TagRules.TagName;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 추가 리포트와 태그 (SPEC 8장). 계획과 별개이고 목표·평가·스냅샷을 바꾸지 않는다(이 클래스는 그 테이블을 건드리지 않는다).
 *
 * <p>잠금 순서는 사용자 → 포트폴리오 → 리포트다. 발행 순서는 계획 발행과 같다(DB 6.1):
 * 파일 예약(커밋) → 업로드 → 한 트랜잭션에서 리비전 생성·파일 연결.
 */
@Service
public class ReportService {

    public static final int MAX_REPORTS_PER_PORTFOLIO = 100;
    public static final int MAX_INSTRUMENTS = 10;
    /** 미발행 리포트의 "최근 발행순" 정렬 키(DB의 published_sort_at와 같은 값). */
    public static final Instant UNPUBLISHED_SORT_AT = Instant.parse("1000-01-01T00:00:00Z");

    public enum Template {
        ANALYSIS("분석", """
                ## 요약

                ## 사업·산업

                ## 숫자로 본 근거

                ## 위험

                ## 결론
                """),
        REVIEW("점검", """
                ## 기간

                ## 무엇이 맞았나

                ## 무엇이 틀렸나

                ## 다음 행동
                """),
        BLANK(null, "");

        private final String suggestedTag;
        private final String skeleton;

        Template(String suggestedTag, String skeleton) {
            this.suggestedTag = suggestedTag;
            this.skeleton = skeleton;
        }

        /** 같은 이름의 태그를 제안만 한다(화면이 미리 채우고 사용자가 지울 수 있다). 서버가 몰래 붙이지 않는다. */
        public String suggestedTag() {
            return suggestedTag;
        }

        public String skeleton() {
            return skeleton;
        }
    }

    public record ReportMeta(ReportRow report, List<TagRow> tags, List<InstrumentRef> instruments) {
    }

    /** 뷰어용 읽기 모델. {@code revision}이 null이면 아직 발행본이 없다. 시세·평가는 없다. */
    public record ReportView(
            ReportMeta meta,
            RevisionRow revision,
            String bodyMarkdown,
            List<OutlineEntry> outline,
            Integer previousRevisionNumber,
            Integer nextRevisionNumber) {
    }

    public record Page(List<ReportMeta> items, Position first, Position last, boolean hasBefore, boolean hasAfter) {
    }

    /** 공개 리포트의 겉모습. {@code mine}은 보는 사람이 작성자인지. */
    public record SharedMeta(
            SharedRow row, boolean mine, List<TagRow> tags, List<InstrumentRef> instruments) {
    }

    public record SharedView(SharedMeta meta, RevisionRow revision, String bodyMarkdown, List<OutlineEntry> outline) {
    }

    public record SharedPage(
            List<SharedMeta> items, Position first, Position last, boolean hasBefore, boolean hasAfter) {
    }

    public record DraftInput(Integer baseRevisionNumber, String title, String summary, String bodyMarkdown) {
    }

    private final ReportStore store;
    private final PortfolioStore portfolios;
    private final LedgerStore ledger;
    private final UserAccountStore users;
    private final ReportObjects objects;
    private final TransactionTemplate tx;
    private final Ids ids;
    private final Clock clock;

    public ReportService(
            ReportStore store, PortfolioStore portfolios, LedgerStore ledger, UserAccountStore users,
            ReportObjects objects, TransactionTemplate tx, Ids ids, Clock clock) {
        this.store = store;
        this.portfolios = portfolios;
        this.ledger = ledger;
        this.users = users;
        this.objects = objects;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 생성·변경·삭제 ---

    @Transactional
    public UUID create(
            UUID ownerUserId, UUID portfolioId, Template template, List<String> tagNames, List<UUID> instrumentIds) {
        // 태그 한도(사용자당 200)와 리포트 한도(포트폴리오당 100)를 지키기 위해 사용자 → 포트폴리오 순서로 잠근다.
        ledger.lockOwner(ownerUserId);
        PortfolioRow portfolio = portfolios.lockPortfolio(portfolioId, ownerUserId).orElseThrow(ReportService::notFound);
        requireWritable(portfolio.status() == PortfolioStatus.ARCHIVED);
        if (store.countNotDeleted(portfolioId) >= MAX_REPORTS_PER_PORTFOLIO) {
            throw new DomainException(
                    ErrorCode.REPORT_LIMIT_EXCEEDED,
                    "포트폴리오마다 추가 리포트는 " + MAX_REPORTS_PER_PORTFOLIO + "개까지 만들 수 있습니다.",
                    Map.of("limit", Integer.toString(MAX_REPORTS_PER_PORTFOLIO)));
        }
        Instant now = clock.instant();
        UUID reportId = ids.next();
        store.insertReport(reportId, portfolioId, ownerUserId, "", now);
        // 템플릿은 시작 뼈대일 뿐 저장하지 않는다.
        store.insertDraft(new DraftRow(
                reportId, null, null, null, (template == null ? Template.BLANK : template).skeleton(), false,
                0, now));
        store.replaceTags(reportId, ownerUserId, resolveTags(ownerUserId, tagNames));
        store.replaceInstruments(reportId, checkedInstruments(instrumentIds));
        return reportId;
    }

    /**
     * 태그(전체 교체)·관련 종목·보관 상태·공개 범위를 바꾼다. 리비전을 만들지 않는다.
     * 보관하면 비공개로 돌아간다. 보관을 풀어도 저절로 다시 공개되지 않는다.
     *
     * @param tagNames null이면 그대로 둔다
     * @param instrumentIds null이면 그대로 둔다
     * @param status null이면 그대로 둔다. ACTIVE 또는 ARCHIVED
     * @param visibility null이면 그대로 둔다. PUBLIC은 발행본이 있는 활성 리포트만 된다
     */
    @Transactional
    public void update(
            UUID ownerUserId, UUID reportId, int expectedVersion, List<String> tagNames, List<UUID> instrumentIds,
            ReportStatus status, Visibility visibility) {
        if (status == ReportStatus.DELETED) {
            throw invalid("status", "상태는 ACTIVE 또는 ARCHIVED여야 합니다.");
        }
        ledger.lockOwner(ownerUserId);
        ReportRow report = lockWritable(ownerUserId, reportId);
        if (report.version() != expectedVersion) {
            throw versionConflict();
        }
        Instant now = clock.instant();
        ReportStatus nextStatus = status == null ? report.status() : status;
        if (visibility == Visibility.PUBLIC) {
            requireShareable(report, nextStatus);
        }
        Visibility nextVisibility = nextStatus == ReportStatus.ARCHIVED
                ? Visibility.PRIVATE
                : visibility == null ? report.visibility() : visibility;
        if (nextVisibility == Visibility.PUBLIC
                && (visibility == Visibility.PUBLIC || tagNames != null || instrumentIds != null)) {
            requireNotRestricted(ownerUserId);
        }
        boolean changed = store.updateState(reportId, nextStatus, nextVisibility, expectedVersion, now);
        if (!changed) {
            throw versionConflict();
        }
        if (tagNames != null) {
            store.replaceTags(reportId, ownerUserId, resolveTags(ownerUserId, tagNames));
        }
        if (instrumentIds != null) {
            store.replaceInstruments(reportId, checkedInstruments(instrumentIds));
        }
    }

    /** 삭제. 목록·조회에서 사라지고 되돌릴 수 없다. 파일은 30일 뒤 정리 작업이 지운다. */
    @Transactional
    public void delete(UUID ownerUserId, UUID reportId, int expectedVersion) {
        ReportRow report = lockWritable(ownerUserId, reportId);
        if (report.version() != expectedVersion) {
            throw versionConflict();
        }
        objects.scheduleDeletion(store.objectKeysOf(reportId));
        store.replaceTags(reportId, ownerUserId, List.of());
        store.replaceInstruments(reportId, List.of());
        store.markDeleted(reportId, clock.instant());
    }

    // --- 초안 ---

    @Transactional(readOnly = true)
    public DraftRow draft(UUID ownerUserId, UUID reportId) {
        require(ownerUserId, reportId);
        return store.findDraft(reportId).orElseThrow(ReportService::notFound);
    }

    /** 초안 저장. 제목이 없어도 저장된다. */
    @Transactional
    public DraftRow saveDraft(UUID ownerUserId, UUID reportId, int expectedVersion, DraftInput input) {
        return saveDraft(ownerUserId, reportId, expectedVersion, input, false);
    }

    /** @param aiWritten AI 연결 키로 저장하면 true. 화면이 사람이 확인하라고 알린다 (ADR 0032) */
    @Transactional
    public DraftRow saveDraft(
            UUID ownerUserId, UUID reportId, int expectedVersion, DraftInput input, boolean aiWritten) {
        ReportRow report = lockWritable(ownerUserId, reportId);
        DraftRow current = store.lockDraft(reportId).orElseThrow(ReportService::notFound);
        if (current.version() != expectedVersion) {
            throw versionConflict();
        }
        String title = blankToNull(input.title());
        String summary = blankToNull(input.summary());
        String body = input.bodyMarkdown() == null ? "" : input.bodyMarkdown();
        ReportRules.validateDraft(title, summary, body);
        Integer base = current.baseRevisionNo();
        if (input.baseRevisionNumber() != null) {
            store.findRevision(reportId, input.baseRevisionNumber())
                    .orElseThrow(() -> invalid("baseRevisionNumber", "없는 리비전입니다."));
            base = input.baseRevisionNumber();
        }
        Instant now = clock.instant();
        DraftRow updated = new DraftRow(
                reportId, base, title, summary, body, aiWritten, expectedVersion + 1, now);
        if (!store.updateDraft(updated, expectedVersion)) {
            throw versionConflict();
        }
        store.draftSaved(report.id(), title, now);
        return updated;
    }

    // --- 발행 ---

    /**
     * 초안을 불변 리비전으로 발행한다. 그때 적용 중인 계획 버전을 함께 기록한다(계획이 없으면 비어 있다).
     *
     * @param expectedDraftVersion 발행하려는 초안의 버전(ETag)
     */
    public RevisionRow publish(UUID ownerUserId, UUID reportId, int expectedDraftVersion) {
        // 1) 잠금 없이 읽어 검증한다.
        DraftRow draft = tx.execute(status -> {
            ReportRow report = require(ownerUserId, reportId);
            requireWritable(report.portfolioArchived());
            if (report.visibility() == Visibility.PUBLIC) {
                // 공개 중인 리포트를 발행하면 새 내용이 바로 남에게 보인다.
                requireNotRestricted(ownerUserId);
            }
            DraftRow found = store.findDraft(reportId).orElseThrow(ReportService::notFound);
            if (found.version() != expectedDraftVersion) {
                throw versionConflict();
            }
            ReportRules.requirePublishable(found.title(), found.summary(), found.bodyMarkdown());
            return found;
        });
        String body = draft.bodyMarkdown() == null ? "" : draft.bodyMarkdown();

        // 2) 파일 예약(커밋) → 업로드. 실패하면 503이고 리비전은 생기지 않는다.
        Reserved reserved = objects.reserve(ownerUserId, "report", body);
        objects.upload(reserved);

        // 3) 한 트랜잭션: 리비전 생성 + 파일 연결. 실패하면 파일은 PENDING으로 남아 정리 작업이 지운다.
        return tx.execute(status -> {
            ReportRow seen = require(ownerUserId, reportId);
            PortfolioRow portfolio =
                    portfolios.lockPortfolio(seen.portfolioId(), ownerUserId).orElseThrow(ReportService::notFound);
            requireWritable(portfolio.status() == PortfolioStatus.ARCHIVED);
            ReportRow report = store.lockReport(reportId, ownerUserId).orElseThrow(ReportService::notFound);
            DraftRow locked = store.lockDraft(reportId).orElseThrow(ReportService::notFound);
            if (locked.version() != expectedDraftVersion) {
                throw versionConflict();
            }
            Instant now = clock.instant();
            int revisionNo = report.latestRevisionNo() == null ? 1 : report.latestRevisionNo() + 1;
            RevisionRow revision = new RevisionRow(
                    ids.next(), reportId, revisionNo, locked.title().strip(), locked.summary(),
                    reserved.objectKey(), reserved.sha256(), ReportRules.length(body),
                    OutlineJson.write(ReportRules.outline(body)), ReportRules.readingMinutes(body),
                    portfolio.currentPlanVersionId(), null, now);
            store.insertRevision(revision, ownerUserId);
            objects.attach(reserved);
            store.published(reportId, revisionNo, revision.title(), revision.summary(), now);
            DraftRow next = new DraftRow(
                    reportId, revisionNo, locked.title(), locked.summary(), body, false, expectedDraftVersion + 1, now);
            if (!store.updateDraft(next, expectedDraftVersion)) {
                throw versionConflict();
            }
            return store.findRevision(reportId, revisionNo).orElseThrow();
        });
    }

    // --- 조회 ---

    @Transactional(readOnly = true)
    public ReportMeta meta(UUID ownerUserId, UUID reportId) {
        return metas(List.of(require(ownerUserId, reportId))).get(0);
    }

    /** 메타 + 발행본(없으면 revision이 null). 본문은 소유권 확인 뒤 저장소에서 읽는다. */
    public ReportView view(UUID ownerUserId, UUID reportId, Integer revisionNumber) {
        ReportMeta meta = meta(ownerUserId, reportId);
        Integer wanted = revisionNumber != null ? revisionNumber : meta.report().latestRevisionNo();
        if (wanted == null) {
            return new ReportView(meta, null, null, List.of(), null, null);
        }
        RevisionRow revision = store.findRevision(reportId, wanted).orElseThrow(ReportService::notFound);
        Integer previous = store.findRevision(reportId, wanted - 1).map(RevisionRow::revisionNo).orElse(null);
        Integer next = store.findRevision(reportId, wanted + 1).map(RevisionRow::revisionNo).orElse(null);
        String body = objects.read(revision.bodyObjectKey(), revision.bodySha256());
        return new ReportView(meta, revision, body, OutlineJson.read(revision.outlineJson()), previous, next);
    }

    @Transactional(readOnly = true)
    public List<RevisionRow> revisions(UUID ownerUserId, UUID reportId, Integer beforeRevisionNumber, int limit) {
        require(ownerUserId, reportId);
        return store.listRevisions(reportId, beforeRevisionNumber, limit);
    }

    /**
     * 목록 한 쪽 (keyset). 저장소(S3)를 읽지 않는다. 쪽을 넘기는 사이 리포트가 늘거나 줄어도 중복·누락이 없다.
     *
     * @param from 이어 볼 위치. 첫 쪽이면 null
     * @param backwards 이전 쪽이면 true
     */
    @Transactional(readOnly = true)
    public Page list(ListQuery query, Position from, boolean backwards, int limit) {
        List<ReportRow> rows = store.list(query, from, backwards, limit);
        if (rows.isEmpty()) {
            return new Page(List.of(), null, null, false, false);
        }
        Position first = positionOf(rows.get(0), query.sort());
        Position last = positionOf(rows.get(rows.size() - 1), query.sort());
        boolean hasBefore = !store.list(query, first, true, 1).isEmpty();
        boolean hasAfter = !store.list(query, last, false, 1).isEmpty();
        return new Page(metas(rows), first, last, hasBefore, hasAfter);
    }

    /** 공개 리포트 한 쪽 (keyset). 남의 것과 내가 공개한 것이 함께 나온다. 저장소(S3)를 읽지 않는다. */
    @Transactional(readOnly = true)
    public SharedPage shared(SharedQuery query, Position from, boolean backwards, int limit) {
        List<SharedRow> rows = store.listShared(query, from, backwards, limit);
        if (rows.isEmpty()) {
            return new SharedPage(List.of(), null, null, false, false);
        }
        Position first = positionOf(rows.get(0).report(), query.sort());
        Position last = positionOf(rows.get(rows.size() - 1).report(), query.sort());
        boolean hasBefore = !store.listShared(query, first, true, 1).isEmpty();
        boolean hasAfter = !store.listShared(query, last, false, 1).isEmpty();
        return new SharedPage(sharedMetas(rows, query.viewerUserId()), first, last, hasBefore, hasAfter);
    }

    /** 공개 리포트 태그 자동 완성. 비공개 리포트의 태그는 나오지 않는다. */
    @Transactional(readOnly = true)
    public List<ReportStore.TagCount> sharedTags(UUID viewerUserId, String text) {
        return store.sharedTags(viewerUserId, TagRules.searchKey(text), 10);
    }

    /** 공개 리포트의 최신 발행본. 볼 수 없는 것은 모두 404다(비공개인지 없는지 알려 주지 않는다). */
    public SharedView sharedView(UUID viewerUserId, UUID reportId) {
        SharedRow row = store.findShared(reportId, viewerUserId).orElseThrow(ReportService::notFound);
        RevisionRow revision = store.findRevision(reportId, row.report().latestRevisionNo())
                .orElseThrow(ReportService::notFound);
        String body = objects.read(revision.bodyObjectKey(), revision.bodySha256());
        return new SharedView(
                sharedMetas(List.of(row), viewerUserId).get(0), revision, body, OutlineJson.read(revision.outlineJson()));
    }

    private List<SharedMeta> sharedMetas(List<SharedRow> rows, UUID viewerUserId) {
        List<UUID> reportIds = rows.stream().map(row -> row.report().id()).toList();
        Map<UUID, List<TagRow>> tags = store.tagsOf(reportIds);
        Map<UUID, List<InstrumentRef>> instruments = store.instrumentsOf(reportIds);
        return rows.stream()
                .map(row -> new SharedMeta(
                        row, row.report().ownerUserId().equals(viewerUserId),
                        tags.getOrDefault(row.report().id(), List.of()),
                        instruments.getOrDefault(row.report().id(), List.of())))
                .toList();
    }

    public static Position positionOf(ReportRow row, Sort sort) {
        return switch (sort) {
            case PUBLISHED_DESC -> new Position(
                    row.latestPublishedAt() == null ? UNPUBLISHED_SORT_AT : row.latestPublishedAt(), null, row.id());
            case UPDATED_DESC -> new Position(row.updatedAt(), null, row.id());
            case TITLE_ASC -> new Position(null, row.sortTitle(), row.id());
        };
    }

    // --- 태그 ---

    @Transactional(readOnly = true)
    public List<TagRow> tags(UUID ownerUserId, String query) {
        String prefix = null;
        if (query != null && !query.isBlank()) {
            // 자동 완성 입력도 태그와 같은 방식으로 정규화해서 비교한다. 규칙에 안 맞는 입력은 결과가 없을 뿐이다.
            try {
                prefix = TagRules.parse(query).normalized();
            } catch (DomainException e) {
                return List.of();
            }
        }
        return store.listTags(ownerUserId, prefix);
    }

    /** 이름 바꾸기. 정규화한 이름이 이미 있으면 409 TAG_CONFLICT(합치지 않는다). 리비전을 만들지 않는다. */
    @Transactional
    public TagRow renameTag(UUID ownerUserId, UUID tagId, int expectedVersion, String newName) {
        TagName name = TagRules.parse(newName);
        ledger.lockOwner(ownerUserId);
        TagRow tag = store.lockTag(tagId, ownerUserId).orElseThrow(ReportService::notFound);
        if (tag.version() != expectedVersion) {
            throw versionConflict();
        }
        if (store.findTagByName(ownerUserId, name.normalized()).filter(other -> !other.id().equals(tagId)).isPresent()) {
            throw tagConflict();
        }
        try {
            if (!store.renameTag(tagId, name.display(), name.normalized(), expectedVersion, clock.instant())) {
                throw versionConflict();
            }
        } catch (DuplicateKeyException e) {
            throw tagConflict();
        }
        return store.findTag(tagId, ownerUserId).orElseThrow();
    }

    /** 태그 삭제. 붙은 리포트에서 모두 떼고 리포트는 남긴다. */
    @Transactional
    public void deleteTag(UUID ownerUserId, UUID tagId, int expectedVersion) {
        ledger.lockOwner(ownerUserId);
        TagRow tag = store.lockTag(tagId, ownerUserId).orElseThrow(ReportService::notFound);
        if (tag.version() != expectedVersion) {
            throw versionConflict();
        }
        store.deleteTag(tagId);
    }

    // --- 내부 ---

    /** 이름 목록을 태그 ID로 바꾼다. 없는 이름은 만든다. 호출 전에 사용자 행을 잠가 둔다. */
    private List<UUID> resolveTags(UUID ownerUserId, List<String> names) {
        if (names == null || names.isEmpty()) {
            return List.of();
        }
        Map<String, TagName> wanted = new LinkedHashMap<>();
        for (String raw : names) {
            TagName name = TagRules.parse(raw);
            // 같은 태그를 다른 모양으로 두 번 적어도 하나다.
            wanted.putIfAbsent(name.normalized(), name);
        }
        if (wanted.size() > TagRules.MAX_PER_REPORT) {
            throw new DomainException(
                    ErrorCode.TAG_LIMIT_EXCEEDED,
                    "리포트 하나에 태그는 " + TagRules.MAX_PER_REPORT + "개까지 붙일 수 있습니다.",
                    Map.of("limit", Integer.toString(TagRules.MAX_PER_REPORT), "scope", "REPORT"));
        }
        List<UUID> tagIds = new ArrayList<>();
        List<TagName> missing = new ArrayList<>();
        for (TagName name : wanted.values()) {
            store.findTagByName(ownerUserId, name.normalized())
                    .ifPresentOrElse(tag -> tagIds.add(tag.id()), () -> missing.add(name));
        }
        if (!missing.isEmpty()) {
            if (store.countTags(ownerUserId) + missing.size() > TagRules.MAX_PER_USER) {
                throw new DomainException(
                        ErrorCode.TAG_LIMIT_EXCEEDED,
                        "태그는 " + TagRules.MAX_PER_USER + "개까지 만들 수 있습니다.",
                        Map.of("limit", Integer.toString(TagRules.MAX_PER_USER), "scope", "USER"));
            }
            Instant now = clock.instant();
            for (TagName name : missing) {
                UUID tagId = ids.next();
                // 표시는 처음 쓴 모양으로 남는다.
                store.insertTag(tagId, ownerUserId, name.display(), name.normalized(), now);
                tagIds.add(tagId);
            }
        }
        return tagIds;
    }

    private Set<UUID> checkedInstruments(List<UUID> instrumentIds) {
        Set<UUID> unique = new LinkedHashSet<>(instrumentIds == null ? List.of() : instrumentIds);
        if (unique.size() > MAX_INSTRUMENTS) {
            throw invalid("instrumentIds", "관련 종목은 " + MAX_INSTRUMENTS + "개까지 붙일 수 있습니다.");
        }
        for (UUID instrumentId : unique) {
            // 목표에 없는 종목도 되지만 카탈로그에는 있어야 한다.
            if (instrumentId == null || ledger.findInstrument(instrumentId).isEmpty()) {
                throw invalid("instrumentIds", "카탈로그에 없는 종목입니다.");
            }
        }
        return unique;
    }

    private List<ReportMeta> metas(List<ReportRow> rows) {
        List<UUID> reportIds = rows.stream().map(ReportRow::id).toList();
        Map<UUID, List<TagRow>> tags = store.tagsOf(reportIds);
        Map<UUID, List<InstrumentRef>> instruments = store.instrumentsOf(reportIds);
        return rows.stream()
                .map(row -> new ReportMeta(
                        row, tags.getOrDefault(row.id(), List.of()), instruments.getOrDefault(row.id(), List.of())))
                .toList();
    }

    private ReportRow require(UUID ownerUserId, UUID reportId) {
        // 포트폴리오 소유자 조건으로 찾는다. 남의 것·삭제된 것은 404.
        return store.findReport(reportId, ownerUserId).orElseThrow(ReportService::notFound);
    }

    /** 포트폴리오 → 리포트 순서로 잠그고, 보관된 포트폴리오면 409. */
    private ReportRow lockWritable(UUID ownerUserId, UUID reportId) {
        ReportRow seen = require(ownerUserId, reportId);
        PortfolioRow portfolio =
                portfolios.lockPortfolio(seen.portfolioId(), ownerUserId).orElseThrow(ReportService::notFound);
        requireWritable(portfolio.status() == PortfolioStatus.ARCHIVED);
        return store.lockReport(reportId, ownerUserId).orElseThrow(ReportService::notFound);
    }

    private static void requireWritable(boolean portfolioArchived) {
        if (portfolioArchived) {
            throw new DomainException(ErrorCode.PORTFOLIO_ARCHIVED, "보관된 포트폴리오의 리포트는 읽기 전용입니다.");
        }
    }

    private static void requireShareable(ReportRow report, ReportStatus nextStatus) {
        if (report.hiddenByOperator()) {
            throw new DomainException(
                    ErrorCode.FORBIDDEN, "운영자가 숨긴 리포트는 공개할 수 없습니다.", Map.of("reason", "CONTENT_HIDDEN"));
        }
        if (report.latestRevisionNo() == null) {
            throw invalid("visibility", "발행한 리포트만 공개할 수 있습니다.");
        }
        if (nextStatus == ReportStatus.ARCHIVED) {
            throw invalid("visibility", "보관된 리포트는 공개할 수 없습니다. 보관을 해제한 뒤 공개해 주세요.");
        }
    }

    /** 커뮤니티 제한 중에는 남에게 보이는 내용을 새로 올리거나 바꿀 수 없다. 비공개로 돌리기·보관·삭제는 된다. */
    private void requireNotRestricted(UUID userId) {
        Instant until = users.findById(userId).map(UserAccount::communityRestrictedUntil).orElse(null);
        if (until != null && until.isAfter(clock.instant())) {
            throw new DomainException(
                    ErrorCode.FORBIDDEN,
                    "커뮤니티 이용이 제한돼 있어 리포트를 공개하거나 공개 중인 리포트를 바꿀 수 없습니다.",
                    Map.of("reason", "COMMUNITY_RESTRICTED", "until", until.toString()));
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    private static DomainException tagConflict() {
        return new DomainException(ErrorCode.TAG_CONFLICT, "같은 이름의 태그가 이미 있습니다.");
    }

    private static DomainException versionConflict() {
        return new DomainException(
                ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
    }

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
