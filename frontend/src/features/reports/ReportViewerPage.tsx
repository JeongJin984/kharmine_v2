import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useParams, useSearchParams } from "react-router";
import { fetchReport, fetchReportDraft, updateReport } from "../../api/reports";
import { formatDateTime } from "../../shared/format";
import { ReportLayout } from "../../shared/markdown/ReportLayout";
import { outlineOf, readingMinutes } from "../../shared/markdown/outline";
import { errorCode, errorMessage } from "../auth/formHelpers";
import { REPORTS_KEY } from "./keys";
import { ShareButton } from "./ShareReport";

/**
 * S18 추가 리포트 뷰어. 투자 논리 뷰어와 별개 화면이고 목표 비중 표·시세·평가는 없다.
 * 발행본이 없으면 초안 미리보기만 된다. 특정 리비전은 `?revision=N`.
 */
export function ReportViewerPage() {
  const { portfolioId = "", reportId = "" } = useParams();
  const [search] = useSearchParams();
  const queryClient = useQueryClient();
  const requested = Number(search.get("revision"));
  const revisionNumber = Number.isInteger(requested) && requested > 0 ? requested : null;
  const report = useQuery({
    queryKey: ["report", reportId, revisionNumber ?? "latest"],
    queryFn: () => fetchReport(reportId, revisionNumber),
    retry: false,
  });
  const unpublished = report.data !== undefined && report.data.latestRevision === null;
  const draft = useQuery({
    queryKey: ["report-draft", reportId],
    queryFn: () => fetchReportDraft(reportId),
    enabled: unpublished,
    retry: false,
  });
  const archive = useMutation({
    mutationFn: () => {
      const current = report.data;
      if (!current) {
        throw new Error("report is not loaded");
      }
      return updateReport(current.report, { status: current.report.status === "ACTIVE" ? "ARCHIVED" : "ACTIVE" });
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ["report", reportId] });
      await queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
    },
  });

  const base = `/portfolios/${portfolioId}/reports`;
  if (report.isPending || (unpublished && draft.isPending)) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (report.isError) {
    const storage = errorCode(report.error) === "REPORT_STORAGE_UNAVAILABLE";
    return (
      <main>
        <p className="form-error" role="alert">
          {storage
            ? "리포트 저장소에 연결하지 못해 본문을 불러올 수 없습니다. 초안은 그대로 남아 있고 편집 화면에서 열 수 있습니다."
            : errorMessage(report.error)}{" "}
          <button type="button" className="link" onClick={() => void report.refetch()}>
            다시 시도
          </button>
        </p>
        <p className="actions">
          <Link to={base}>리포트 목록으로</Link>
          {storage && <Link to={`${base}/${reportId}/edit`}>초안 열기</Link>}
        </p>
      </main>
    );
  }

  const { report: meta, latestRevision: revision } = report.data;
  const tagChips =
    meta.tags.length === 0
      ? "–"
      : meta.tags.map((tag) => (
          <Link key={tag.tagId} className="chip" to={`${base}?tag=${tag.tagId}`}>
            #{tag.name}
          </Link>
        ));
  const related = meta.instruments.length > 0 && (
    <section aria-label="관련 종목">
      <h2>관련 종목</h2>
      <ul>
        {meta.instruments.map((instrument) => (
          <li key={instrument.instrumentId}>
            {instrument.name} ({instrument.symbol}) · {instrument.market}
          </li>
        ))}
      </ul>
    </section>
  );

  return (
    <main className="report-page">
      <nav className="toolbar bar no-print" aria-label="리포트 이동">
        <Link to={base}>리포트 목록</Link>
        {revision && revision.previousRevisionNumber !== null && (
          <Link to={`${base}/${reportId}?revision=${revision.previousRevisionNumber}`}>‹ 이전 리비전 r{revision.previousRevisionNumber}</Link>
        )}
        {revision && revision.nextRevisionNumber !== null && (
          <Link to={`${base}/${reportId}?revision=${revision.nextRevisionNumber}`}>다음 리비전 r{revision.nextRevisionNumber} ›</Link>
        )}
        <Link to={`${base}/${reportId}/edit`}>편집</Link>
        {revision && <Link to={`${base}/${reportId}/edit?restore=${revision.revisionNumber}`}>이 리비전으로 새 초안</Link>}
        <ShareButton report={meta} className="secondary" />
        <button type="button" className="secondary" disabled={archive.isPending} onClick={() => archive.mutate()}>
          {meta.status === "ACTIVE" ? "보관" : "보관 해제"}
        </button>
        <button type="button" className="secondary" onClick={() => window.print()}>
          인쇄
        </button>
      </nav>
      {archive.isError && (
        <p className="form-error" role="alert">
          {errorMessage(archive.error)}
        </p>
      )}
      {meta.status === "ARCHIVED" && (
        <p className="form-info no-print" role="status">
          보관된 리포트입니다. 목록 기본 화면에서는 보이지 않습니다.
        </p>
      )}
      {revision ? (
        <ReportLayout
          title={revision.title}
          summary={revision.summary}
          facts={[
            ["포트폴리오", <Link key="p" to={`/portfolios/${portfolioId}`}>{meta.portfolioName}</Link>],
            ["태그", tagChips],
            ["리비전", `r${revision.revisionNumber}`],
            ["발행", formatDateTime(revision.publishedAt)],
            ["작성 당시 계획", revision.planVersionNumberAtPublish === null ? "계획 없음" : `v${revision.planVersionNumberAtPublish}`],
            ["공개", meta.visibility === "PUBLIC" ? "공개" : "비공개"],
            ["예상 읽기 시간", `약 ${revision.readingMinutes}분`],
          ]}
          outline={revision.outline}
          markdown={revision.bodyMarkdown}
          afterBody={related}
        />
      ) : draft.data ? (
        <ReportLayout
          draftPreview
          title={draft.data.reportTitle}
          summary={draft.data.reportSummary}
          facts={[
            ["포트폴리오", meta.portfolioName],
            ["태그", tagChips],
            ["리비전", "초안"],
            ["발행", "초안"],
            ["예상 읽기 시간", `약 ${readingMinutes(draft.data.bodyMarkdown)}분`],
          ]}
          outline={outlineOf(draft.data.bodyMarkdown)}
          markdown={draft.data.bodyMarkdown}
          afterBody={related}
        />
      ) : (
        <p className="form-error" role="alert">
          {errorMessage(draft.error)}
        </p>
      )}
    </main>
  );
}
