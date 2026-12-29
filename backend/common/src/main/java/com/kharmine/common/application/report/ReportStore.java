package com.kharmine.common.application.report;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 추가 리포트·태그 저장소 (DB 6장). 구현은 persistence 패키지.
 * 사용자 자원을 찾는 메서드는 모두 소유자 조건을 쿼리에 포함하고, 삭제된 리포트는 돌려주지 않는다.
 */
public interface ReportStore {

    enum ReportStatus {
        ACTIVE,
        ARCHIVED,
        DELETED
    }

    /** 공개 범위. PUBLIC이면 다른 로그인 회원도 최신 발행본을 본다. 기본은 PRIVATE. */
    enum Visibility {
        PRIVATE,
        PUBLIC
    }

    enum Sort {
        /** 최근 발행순(기본). 미발행은 맨 뒤. */
        PUBLISHED_DESC,
        UPDATED_DESC,
        TITLE_ASC
    }

    enum TagMatch {
        ALL,
        ANY
    }

    record ReportRow(
            UUID id,
            UUID portfolioId,
            String portfolioName,
            boolean portfolioArchived,
            UUID ownerUserId,
            ReportStatus status,
            Visibility visibility,
            boolean hiddenByOperator,
            Integer latestRevisionNo,
            String latestTitle,
            String latestSummary,
            Instant latestPublishedAt,
            Integer planVersionNoAtPublish,
            String sortTitle,
            boolean hasUnpublishedDraft,
            int version,
            Instant createdAt,
            Instant updatedAt) {
    }

    record DraftRow(
            UUID reportId, Integer baseRevisionNo, String title, String summary, String bodyMarkdown, boolean aiWritten,
            int version, Instant updatedAt) {
    }

    /** 발행본. 본문은 여기 없고 {@code bodyObjectKey}의 파일에 있다. */
    record RevisionRow(
            UUID id,
            UUID reportId,
            int revisionNo,
            String title,
            String summary,
            String bodyObjectKey,
            String bodySha256,
            int bodyChars,
            String outlineJson,
            int readingMinutes,
            UUID planVersionId,
            Integer planVersionNo,
            Instant createdAt) {
    }

    record TagRow(UUID id, String displayName, String normalizedName, int version, int reportCount) {
    }

    record InstrumentRef(UUID instrumentId, String symbol, String name, String market) {
    }

    /**
     * 목록 조건. {@code portfolioIds}가 null이면 내 모든 포트폴리오. 남의 태그·포트폴리오 ID는 소유자 조건 때문에 0건이 된다.
     */
    record ListQuery(
            UUID ownerUserId,
            Collection<UUID> portfolioIds,
            ReportStatus status,
            List<UUID> tagIds,
            TagMatch tagMatch,
            UUID instrumentId,
            Sort sort) {
    }

    /** 공개 리포트 한 줄. 작성자는 공개 프로필 ID와 닉네임뿐이다. */
    record SharedRow(ReportRow report, UUID authorProfileId, String authorNickname) {
    }

    /**
     * 공개 리포트 목록 조건. 보는 사람이 차단한 작성자의 것은 빠진다.
     *
     * @param title 포트폴리오 이름이나 리포트 제목에 들어 있는 글자. null이면 거르지 않는다
     * @param normalizedTag 태그 이름에 들어 있는 글자(정규화한 모양). null이면 거르지 않는다
     */
    record SharedQuery(UUID viewerUserId, String title, String normalizedTag, UUID instrumentId, Sort sort) {
    }

    /** keyset 위치: 정렬 키(시각 또는 제목)와 id. */
    record Position(Instant time, String title, UUID id) {
    }

    // --- 리포트 ---

    int countNotDeleted(UUID portfolioId);

    void insertReport(UUID id, UUID portfolioId, UUID ownerUserId, String sortTitle, Instant now);

    Optional<ReportRow> findReport(UUID reportId, UUID ownerUserId);

    /** SELECT … FOR UPDATE. 리포트를 바꾸는 트랜잭션은 포트폴리오 행 다음에 이 행을 잠근다. */
    Optional<ReportRow> lockReport(UUID reportId, UUID ownerUserId);

    /** 보관 상태와 공개 범위를 저장하고 버전을 올린다. 태그·관련 종목만 바뀌었을 때도 같은 값으로 부른다. */
    boolean updateState(UUID reportId, ReportStatus status, Visibility visibility, int expectedVersion, Instant now);

    void markDeleted(UUID reportId, Instant now);

    /** 초안이 저장됐다. 한 번도 발행하지 않았으면 정렬용 제목도 초안 제목을 따른다. */
    void draftSaved(UUID reportId, String draftTitle, Instant now);

    void published(UUID reportId, int revisionNo, String title, String summary, Instant now);

    /**
     * 목록 한 쪽. {@code from}이 null이면 처음부터, 아니면 그 위치 다음(또는 {@code backwards}면 그 앞)부터다.
     * 결과는 항상 정렬 순서대로 돌려준다.
     */
    List<ReportRow> list(ListQuery query, Position from, boolean backwards, int limit);

    /** 자동 완성에 보일 태그와 그 태그가 붙은 공개 리포트 수. */
    record TagCount(String name, int count) {
    }

    /**
     * 이 사람에게 보이는 공개 리포트의 태그만, 많이 쓰인 순. {@link #findShared}와 같은 조건이 걸린다.
     *
     * @param normalizedText 태그 이름에 들어 있는 글자. null이면 모두
     */
    List<TagCount> sharedTags(UUID viewerUserId, String normalizedText, int limit);

    /** 공개 리포트 한 쪽. {@link #findShared}와 같은 조건이 걸린다. */
    List<SharedRow> listShared(SharedQuery query, Position from, boolean backwards, int limit);

    /**
     * 이 사람이 볼 수 있는 공개 리포트. 공개·활성·발행본 있음, 운영자가 숨기지 않음, 포트폴리오가 보관되지 않음, 작성자 계정이 활성,
     * 보는 사람이 차단하지 않은 작성자일 때만 찾는다.
     */
    Optional<SharedRow> findShared(UUID reportId, UUID viewerUserId);

    // --- 초안 ---

    void insertDraft(DraftRow draft);

    Optional<DraftRow> findDraft(UUID reportId);

    Optional<DraftRow> lockDraft(UUID reportId);

    boolean updateDraft(DraftRow draft, int expectedVersion);

    // --- 리비전 ---

    void insertRevision(RevisionRow revision, UUID createdBy);

    Optional<RevisionRow> findRevision(UUID reportId, int revisionNo);

    /** 최근 것부터. {@code beforeRevisionNo}가 있으면 그보다 작은 번호만. */
    List<RevisionRow> listRevisions(UUID reportId, Integer beforeRevisionNo, int limit);

    List<String> objectKeysOf(UUID reportId);

    // --- 관련 종목 ---

    void replaceInstruments(UUID reportId, Collection<UUID> instrumentIds);

    Map<UUID, List<InstrumentRef>> instrumentsOf(Collection<UUID> reportIds);

    // --- 태그 ---

    int countTags(UUID ownerUserId);

    Optional<TagRow> findTagByName(UUID ownerUserId, String normalizedName);

    Optional<TagRow> findTag(UUID tagId, UUID ownerUserId);

    Optional<TagRow> lockTag(UUID tagId, UUID ownerUserId);

    void insertTag(UUID id, UUID ownerUserId, String displayName, String normalizedName, Instant now);

    boolean renameTag(UUID tagId, String displayName, String normalizedName, int expectedVersion, Instant now);

    /** 리포트에서 모두 떼고 태그를 지운다. 리포트는 남는다. */
    void deleteTag(UUID tagId);

    /** {@code prefix}가 있으면 정규화 이름의 접두 일치. 사용 횟수 많은 순, 같으면 이름순. */
    List<TagRow> listTags(UUID ownerUserId, String normalizedPrefix);

    void replaceTags(UUID reportId, UUID ownerUserId, Collection<UUID> tagIds);

    Map<UUID, List<TagRow>> tagsOf(Collection<UUID> reportIds);
}
