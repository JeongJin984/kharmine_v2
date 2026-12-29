import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useEffect, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router";
import { type Instrument, searchInstruments } from "../../api/ledger";
import {
  type ReportDetail,
  type ReportDraft,
  type ReportTemplate,
  createReport,
  fetchReport,
  fetchReportDraft,
  publishReport,
  saveReportDraft,
  updateReport,
} from "../../api/reports";
import { formatDateTime } from "../../shared/format";
import { ReportLayout } from "../../shared/markdown/ReportLayout";
import { outlineOf, readingMinutes } from "../../shared/markdown/outline";
import { errorCode, errorMessage } from "../auth/formHelpers";
import { PortfolioShell } from "../portfolios/PortfolioShell";
import { REPORTS_KEY } from "./keys";
import { TagInput } from "./TagInput";

const BODY_MAX = 50_000;
const MAX_INSTRUMENTS = 10;
const STORAGE_ERRORS = ["REPORT_STORAGE_UNAVAILABLE", "REPORT_INTEGRITY_FAILED"];

const TEMPLATES: { value: ReportTemplate; label: string; sections: string; tag: string | null }[] = [
  { value: "ANALYSIS", label: "분석", sections: "요약 / 사업·산업 / 숫자로 본 근거 / 위험 / 결론", tag: "분석" },
  { value: "REVIEW", label: "점검", sections: "기간 / 무엇이 맞았나 / 무엇이 틀렸나 / 다음 행동", tag: "점검" },
  { value: "BLANK", label: "빈 문서", sections: "뼈대 없이 시작", tag: null },
];

/** S17 새 리포트: 템플릿(시작 뼈대일 뿐 저장되지 않음)·태그·관련 종목을 고르고 초안을 만든다. */
export function NewReportPage() {
  const { portfolioId = "" } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [template, setTemplate] = useState<ReportTemplate>("ANALYSIS");
  const [tags, setTags] = useState<string[]>([]);
  const [instruments, setInstruments] = useState<Instrument[]>([]);
  const create = useMutation({
    mutationFn: () => createReport(portfolioId, { template, tags, instrumentIds: instruments.map((instrument) => instrument.id) }),
    onSuccess: async (created) => {
      await queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
      await queryClient.invalidateQueries({ queryKey: ["report-tags"] });
      await navigate(`/portfolios/${portfolioId}/reports/${created.report.reportId}/edit`, { replace: true });
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    create.mutate();
  };
  const chosen = TEMPLATES.find((option) => option.value === template);
  return (
    <PortfolioShell portfolioId={portfolioId}>
      {(detail) =>
        detail.portfolio.status === "ARCHIVED" ? (
          <p className="empty">보관된 포트폴리오에는 리포트를 새로 쓸 수 없습니다.</p>
        ) : (
          <form className="card" onSubmit={submit} aria-label="새 리포트">
            <h2>새 리포트</h2>
            <fieldset>
              <legend>템플릿 (시작 뼈대일 뿐이며 저장되지 않습니다)</legend>
              {TEMPLATES.map((option) => (
                <label key={option.value} className="inline">
                  <input type="radio" name="template" checked={template === option.value} onChange={() => setTemplate(option.value)} />{" "}
                  {option.label} <span className="muted">— {option.sections}</span>
                </label>
              ))}
            </fieldset>
            <TagInput value={tags} onChange={setTags} suggestions={chosen?.tag ? [chosen.tag] : []} />
            <InstrumentPicker value={instruments} onChange={setInstruments} />
            <p className="hint">리포트는 목표 비중과 평가에 영향을 주지 않습니다. 본인만 볼 수 있습니다.</p>
            <div className="actions">
              <Link className="button secondary" to={`/portfolios/${portfolioId}/reports`}>취소</Link>
              <button type="submit" disabled={create.isPending}>
                초안 만들기
              </button>
            </div>
            {create.isError && (
              <p className="form-error" role="alert">
                {errorMessage(create.error)}
              </p>
            )}
          </form>
        )
      }
    </PortfolioShell>
  );
}

/** S17 리포트 편집: 초안 저장·미리보기·발행, 태그와 관련 종목. */
export function ReportEditorPage() {
  const { portfolioId = "", reportId = "" } = useParams();
  const [search, setSearch] = useSearchParams();
  const restore = Number(search.get("restore"));
  // 발행이 실패하면 초안을 다시 읽으면서 폼이 새로 열린다. 오류 문구는 그 위에 남겨 둔다.
  const [publishError, setPublishError] = useState<string | null>(null);
  const report = useQuery({ queryKey: ["report", reportId, "latest"], queryFn: () => fetchReport(reportId), retry: false });
  const draft = useQuery({ queryKey: ["report-draft", reportId], queryFn: () => fetchReportDraft(reportId), retry: false });
  const restored = useQuery({
    queryKey: ["report", reportId, restore],
    queryFn: () => fetchReport(reportId, restore),
    enabled: Number.isInteger(restore) && restore > 0,
    retry: false,
  });

  return (
    <PortfolioShell portfolioId={portfolioId}>
      {(detail) => {
        if (detail.portfolio.status === "ARCHIVED") {
          return <p className="empty">보관된 포트폴리오의 리포트는 읽기 전용입니다.</p>;
        }
        if (report.isPending || draft.isPending || (restore > 0 && restored.isPending)) {
          return <p role="status">불러오는 중…</p>;
        }
        // 저장소 장애로 발행본을 못 읽어도 초안(DB)은 열 수 있어야 한다. 그때는 태그·관련 종목 편집만 잠시 숨긴다.
        const storageDown = STORAGE_ERRORS.includes(errorCode(report.error) ?? "");
        const failed = (storageDown ? null : report.error) ?? draft.error ?? (restore > 0 ? restored.error : null);
        if (failed || (!report.data && !storageDown) || !draft.data) {
          return (
            <p className="form-error" role="alert">
              {errorMessage(failed)} <Link to={`/portfolios/${portfolioId}/reports`}>목록으로</Link>
            </p>
          );
        }
        const revision = restore > 0 ? restored.data?.latestRevision : null;
        const initial = revision
          ? { title: revision.title, summary: revision.summary ?? "", body: revision.bodyMarkdown }
          : { title: draft.data.reportTitle ?? "", summary: draft.data.reportSummary ?? "", body: draft.data.bodyMarkdown ?? "" };
        return (
          <>
            {publishError && (
              <p className="form-error" role="alert">
                {publishError}
              </p>
            )}
            <DraftForm
            // 폼은 자기 상태를 스스로 지닌다. 저장·발행 실패로 다시 열리지 않는다(입력하던 내용을 덮어쓰지 않게).
            key={`restore:${restore}`}
            portfolioId={portfolioId}
            portfolioName={detail.portfolio.name}
            report={report.data ?? null}
            reportId={reportId}
            draft={draft.data}
            initial={initial}
            restoredFrom={revision ? restore : null}
            onRestoreHandled={() => setSearch({})}
            onPublishResult={setPublishError}
            />
          </>
        );
      }}
    </PortfolioShell>
  );
}

function DraftForm({
  portfolioId,
  portfolioName,
  report,
  reportId,
  draft,
  initial,
  restoredFrom,
  onRestoreHandled,
  onPublishResult,
}: {
  /** 발행 실패 문구(성공·재시도 시 null). */
  onPublishResult: (message: string | null) => void;
  portfolioId: string;
  portfolioName: string;
  /** 저장소 장애로 메타를 읽지 못했으면 null. */
  report: ReportDetail | null;
  reportId: string;
  draft: ReportDraft;
  initial: { title: string; summary: string; body: string };
  restoredFrom: number | null;
  onRestoreHandled: () => void;
}) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [title, setTitle] = useState(initial.title);
  const [summary, setSummary] = useState(initial.summary);
  const [body, setBody] = useState(initial.body);
  const [dirty, setDirty] = useState(restoredFrom !== null);
  // 서버에 마지막으로 저장된 초안(버전·저장 시각).
  const [saved, setSaved] = useState(draft);
  const [tab, setTab] = useState<"EDIT" | "PREVIEW">("EDIT");
  const edit = (setter: (value: string) => void) => (value: string) => {
    setter(value);
    setDirty(true);
  };

  // 저장하지 않은 내용이 있으면 창을 닫기 전에 묻는다.
  useEffect(() => {
    if (!dirty) {
      return;
    }
    const warn = (event: BeforeUnloadEvent) => event.preventDefault();
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [dirty]);

  const input = () => ({
    reportTitle: title.trim() === "" ? null : title,
    reportSummary: summary.trim() === "" ? null : summary,
    bodyMarkdown: body,
    baseRevisionNumber: restoredFrom ?? undefined,
  });
  const save = useMutation({
    mutationFn: () => saveReportDraft(reportId, saved.version, input()),
    onSuccess: async (result) => {
      setSaved(result);
      setDirty(false);
      queryClient.setQueryData(["report-draft", reportId], result);
      await queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
      onRestoreHandled();
    },
  });
  const publish = useMutation({
    mutationFn: async () => {
      onPublishResult(null);
      // 편집한 내용이 있으면 먼저 저장하고, 저장된 그 초안을 발행한다.
      let current = saved;
      if (dirty) {
        current = await saveReportDraft(reportId, saved.version, input());
        // 저장까지는 됐다. 발행이 실패해도(저장소 장애 등) 입력 내용과 새 버전은 그대로 둔다.
        setSaved(current);
        setDirty(false);
        queryClient.setQueryData(["report-draft", reportId], current);
      }
      return publishReport(reportId, current.version);
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
      await queryClient.invalidateQueries({ queryKey: ["report", reportId] });
      await queryClient.invalidateQueries({ queryKey: ["report-draft", reportId] });
      await navigate(`/portfolios/${portfolioId}/reports/${reportId}`);
    },
    // 저장은 됐는데 발행만 실패했을 수 있다(저장소 장애 등). 초안을 다시 읽어 버전을 맞춘다.
    onError: (error) => {
      onPublishResult(
        errorCode(error) === "REPORT_STORAGE_UNAVAILABLE"
          ? "리포트 저장소에 연결하지 못해 발행하지 못했습니다. 초안은 그대로 남아 있습니다. 잠시 후 다시 시도해 주세요."
          : `발행하지 못했습니다. ${errorMessage(error)} 고친 내용은 초안으로 저장돼 있습니다.`,
      );
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };
  const bodyLength = Array.from(body).length;
  const outline = outlineOf(body);

  return (
    <>
      <p className="muted">
        <Link to={`/portfolios/${portfolioId}/reports`}>리포트</Link> / {report?.report.title || title || "(제목 없음)"}
        {report && report.report.latestRevisionNumber !== null && ` · 최근 발행 r${report.report.latestRevisionNumber}`}
      </p>
      {restoredFrom !== null && (
        <p className="form-info" role="status">
          리비전 r{restoredFrom}의 내용을 불러왔습니다. 아직 저장되지 않았습니다.
        </p>
      )}
      {report ? (
        <ReportAttributes report={report} />
      ) : (
        <p className="form-info" role="status">
          리포트 저장소에 연결하지 못해 발행본과 태그를 불러오지 못했습니다. 초안은 계속 고치고 저장할 수 있습니다.
        </p>
      )}
      <div role="tablist" aria-label="편집 방식" className="tabs">
        <button type="button" role="tab" aria-selected={tab === "EDIT"} onClick={() => setTab("EDIT")}>
          편집
        </button>
        <button type="button" role="tab" aria-selected={tab === "PREVIEW"} onClick={() => setTab("PREVIEW")}>
          미리보기
        </button>
      </div>
      {tab === "PREVIEW" ? (
        // 미리보기는 지금 편집 중인 내용을 이 브라우저에서만 그린다. 서버에 보내지 않는다.
        <ReportLayout
          draftPreview
          title={title}
          summary={summary}
          facts={[
            ["포트폴리오", portfolioName],
            ["리비전", "초안"],
            ["발행", "초안"],
            ["예상 읽기 시간", `약 ${readingMinutes(body)}분`],
          ]}
          outline={outline}
          markdown={body}
        />
      ) : (
        <form onSubmit={submit} aria-label="리포트 작성">
          <div className="form-grid">
            <label>
              제목 (발행 시 필수, 120자)
              <input value={title} maxLength={120} onChange={(event) => edit(setTitle)(event.target.value)} />
            </label>
            <label>
              요약 (선택, 300자)
              <input value={summary} maxLength={300} onChange={(event) => edit(setSummary)(event.target.value)} />
            </label>
          </div>
          <label>
            본문 (Markdown, 제목은 ##부터)
            <textarea rows={18} value={body} onChange={(event) => edit(setBody)(event.target.value)} aria-describedby="report-count" />
          </label>
          <p id="report-count" className={bodyLength > BODY_MAX ? "form-error" : "hint"}>
            {bodyLength.toLocaleString("ko-KR")} / {BODY_MAX.toLocaleString("ko-KR")}자 · 개요:{" "}
            {outline.length === 0 ? "제목 없음" : outline.map((entry) => entry.text).join(" · ")}
          </p>
          <div className="actions">
            <button type="submit" disabled={save.isPending || publish.isPending || !dirty}>
              초안 저장
            </button>
            <button type="button" disabled={save.isPending || publish.isPending} onClick={() => publish.mutate()}>
              발행
            </button>
            <span className="hint">마지막 저장 {formatDateTime(saved.updatedAt)}</span>
          </div>
          <p className="hint">
            발행본은 고칠 수 없습니다. 고치려면 새 리비전을 발행합니다. 발행하면 지금 적용 중인 계획 버전이 함께 기록됩니다.
            {report?.report.visibility === "PUBLIC" && !report.report.hiddenByOperator && " 공개 중인 리포트라 발행하면 새 내용이 바로 다른 회원에게 보입니다."}
          </p>
          {save.isSuccess && !dirty && (
            <p className="form-info" role="status">
              초안을 저장했습니다.
            </p>
          )}
          {save.isError && (
            <p className="form-error" role="alert">
              {errorMessage(save.error)}
            </p>
          )}
        </form>
      )}
    </>
  );
}

/** 태그·관련 종목. 바꿔도 리비전은 생기지 않는다(리포트 정리용 속성). */
function ReportAttributes({ report }: { report: ReportDetail }) {
  const queryClient = useQueryClient();
  const [tags, setTags] = useState(report.report.tags.map((tag) => tag.name));
  const [instruments, setInstruments] = useState<Instrument[]>(
    report.report.instruments.map((instrument) => ({
      id: instrument.instrumentId,
      market: instrument.market,
      symbol: instrument.symbol,
      name: instrument.name,
      currency: "",
      assetType: "",
      fractionalAllowed: false,
    })),
  );
  const [changed, setChanged] = useState(false);
  const save = useMutation({
    mutationFn: () => updateReport(report.report, { tags, instrumentIds: instruments.map((instrument) => instrument.id) }),
    onSuccess: async () => {
      setChanged(false);
      await queryClient.invalidateQueries({ queryKey: ["report", report.report.reportId] });
      await queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
      await queryClient.invalidateQueries({ queryKey: ["report-tags"] });
    },
  });
  return (
    <details className="group" open={changed || undefined}>
      <summary>
        태그 {tags.length}개 · 관련 종목 {instruments.length}개
      </summary>
      <TagInput
        value={tags}
        onChange={(next) => {
          setTags(next);
          setChanged(true);
        }}
      />
      <InstrumentPicker
        value={instruments}
        onChange={(next) => {
          setInstruments(next);
          setChanged(true);
        }}
      />
      <div className="actions">
        <button type="button" className="secondary" disabled={!changed || save.isPending} onClick={() => save.mutate()}>
          태그·관련 종목 저장
        </button>
      </div>
      {save.isError && (
        <p className="form-error" role="alert">
          {errorMessage(save.error)}
        </p>
      )}
    </details>
  );
}

/** 관련 종목 0~10개. 목표에 없는 종목도 된다(목록 필터용). */
function InstrumentPicker({ value, onChange }: { value: Instrument[]; onChange: (instruments: Instrument[]) => void }) {
  const [query, setQuery] = useState("");
  const results = useQuery({ queryKey: ["instruments", query], queryFn: () => searchInstruments(query), enabled: query.trim() !== "" });
  const add = (instrument: Instrument) => {
    if (value.length < MAX_INSTRUMENTS && !value.some((picked) => picked.id === instrument.id)) {
      onChange([...value, instrument]);
    }
    setQuery("");
  };
  return (
    <div>
      <ul className="chips" aria-label="관련 종목">
        {value.map((instrument) => (
          <li key={instrument.id}>
            {instrument.name} ({instrument.symbol}){" "}
            <button
              type="button"
              className="link"
              aria-label={`${instrument.name} 빼기`}
              onClick={() => onChange(value.filter((picked) => picked.id !== instrument.id))}
            >
              ×
            </button>
          </li>
        ))}
      </ul>
      <label className="inline">
        관련 종목 ({value.length}/{MAX_INSTRUMENTS})
        <input
          value={query}
          placeholder="종목명 또는 코드"
          disabled={value.length >= MAX_INSTRUMENTS}
          onChange={(event) => setQuery(event.target.value)}
        />
      </label>
      {results.data && query.trim() !== "" && (
        <ul className="choices">
          {results.data.length === 0 && <li className="muted">찾는 종목이 없습니다.</li>}
          {results.data.slice(0, 8).map((instrument) => (
            <li key={instrument.id}>
              <button type="button" className="link" onClick={() => add(instrument)}>
                {instrument.name} ({instrument.symbol}) · {instrument.market}
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
