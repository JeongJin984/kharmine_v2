import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useEffect, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router";
import { type Instrument, searchInstruments } from "../../api/ledger";
import {
  type PlanDraft,
  type PlanDraftInput,
  type PlanTarget,
  type PortfolioDetail,
  fetchPlan,
  fetchPlanDraft,
  publishPlan,
  savePlanDraft,
} from "../../api/portfolios";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { formatDateTime, formatPct } from "../../shared/format";
import { ReportLayout } from "../../shared/markdown/ReportLayout";
import { outlineOf, readingMinutes } from "../../shared/markdown/outline";
import { errorMessage } from "../auth/formHelpers";
import { PortfolioShell } from "./PortfolioShell";
import { TargetTable } from "./ThesisViewerPage";

const BODY_MAX = 50_000;

interface TargetRow {
  key: string;
  label: string;
  weight: string;
  tolerance: string;
}

interface FormState {
  title: string;
  summary: string;
  markdown: string;
  reason: string;
  defaultTolerance: string;
  targets: TargetRow[];
}

function toForm(source: {
  reportTitle: string | null;
  reportSummary: string | null;
  thesisMarkdown: string | null;
  changeReason?: string | null;
  defaultTolerancePp: string;
  targets: PlanTarget[];
}): FormState {
  return {
    title: source.reportTitle ?? "",
    summary: source.reportSummary ?? "",
    markdown: source.thesisMarkdown ?? "",
    reason: source.changeReason ?? "",
    defaultTolerance: trimZeros(source.defaultTolerancePp),
    targets: source.targets.map((target) => ({
      key: target.key,
      label: target.label,
      weight: trimZeros(target.targetWeightPct),
      tolerance: target.tolerancePp === null ? "" : trimZeros(target.tolerancePp),
    })),
  };
}

/** "40.000000" → "40". 글자만 다듬는다(숫자로 바꾸지 않는다). */
function trimZeros(value: string): string {
  return value.includes(".") ? value.replace(/0+$/, "").replace(/\.$/, "") : value;
}

function toInput(form: FormState, basePlanVersionNumber?: number): PlanDraftInput {
  return {
    basePlanVersionNumber,
    targets: form.targets.map((target) => ({
      key: target.key,
      targetWeightPct: target.weight.trim(),
      tolerancePp: target.tolerance.trim() === "" ? null : target.tolerance.trim(),
    })),
    defaultTolerancePp: form.defaultTolerance.trim() === "" ? "3" : form.defaultTolerance.trim(),
    reportTitle: form.title.trim() === "" ? null : form.title,
    reportSummary: form.summary.trim() === "" ? null : form.summary,
    thesisMarkdown: form.markdown,
    changeReason: form.reason.trim() === "" ? null : form.reason,
  };
}

/** S09 투자 논리 리포트 작성: 제목·요약·Markdown 본문·목표 비중·변경 사유, 저장·미리보기·발행. */
export function PlanEditorPage() {
  const { portfolioId = "" } = useParams();
  return <PortfolioShell portfolioId={portfolioId}>{(detail) => <Editor portfolioId={portfolioId} detail={detail} />}</PortfolioShell>;
}

function Editor({ portfolioId, detail }: { portfolioId: string; detail: PortfolioDetail }) {
  const [search, setSearch] = useSearchParams();
  const restore = Number(search.get("restore"));
  // 발행이 실패하면 초안을 다시 읽으면서 폼이 새로 열린다. 오류 문구는 그 위에 남겨 둔다.
  const [publishError, setPublishError] = useState<string | null>(null);
  const draft = useQuery({ queryKey: ["plan-draft", portfolioId], queryFn: () => fetchPlanDraft(portfolioId) });
  const restored = useQuery({
    queryKey: ["plan", portfolioId, restore],
    queryFn: () => fetchPlan(portfolioId, restore),
    enabled: Number.isInteger(restore) && restore > 0,
    retry: false,
  });

  if (detail.portfolio.status === "ARCHIVED") {
    return <p className="empty">보관된 포트폴리오는 계획을 바꿀 수 없습니다. 이력 메뉴에서 발행한 리포트를 볼 수 있습니다.</p>;
  }
  if (draft.isPending || (restore > 0 && restored.isPending)) {
    return <p role="status">불러오는 중…</p>;
  }
  if (draft.isError) {
    return (
      <p className="form-error" role="alert">
        {errorMessage(draft.error)}{" "}
        <button type="button" className="link" onClick={() => void draft.refetch()}>
          다시 시도
        </button>
      </p>
    );
  }
  if (restore > 0 && restored.isError) {
    return (
      <p className="form-error" role="alert">
        {errorMessage(restored.error)}{" "}
        <button type="button" className="link" onClick={() => setSearch({})}>
          복원하지 않고 초안 열기
        </button>
      </p>
    );
  }
  const initial = restore > 0 && restored.data ? { ...toForm(restored.data), reason: "" } : toForm(draft.data);
  return (
    <>
      {publishError && (
        <p className="form-error" role="alert">
          발행하지 못했습니다. {publishError} 고친 내용은 초안으로 저장돼 있습니다.
        </p>
      )}
      <EditorForm
      // 폼은 자기 상태를 스스로 지닌다. 저장·발행 실패로 다시 열리지 않는다(입력하던 내용을 덮어쓰지 않게).
      key={`restore:${restore}`}
      portfolioId={portfolioId}
      detail={detail}
      draft={draft.data}
      initial={initial}
      restoredFrom={restore > 0 ? restore : null}
      onRestoreHandled={() => setSearch({})}
      onPublishResult={setPublishError}
      />
    </>
  );
}

function EditorForm({
  portfolioId,
  detail,
  draft,
  initial,
  restoredFrom,
  onRestoreHandled,
  onPublishResult,
}: {
  portfolioId: string;
  detail: PortfolioDetail;
  draft: PlanDraft;
  initial: FormState;
  restoredFrom: number | null;
  onRestoreHandled: () => void;
  /** 발행 실패 문구(성공·재시도 시 null). */
  onPublishResult: (message: string | null) => void;
}) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [form, setForm] = useState(initial);
  const [dirty, setDirty] = useState(restoredFrom !== null);
  // 서버에 마지막으로 저장된 초안(버전·합계·저장 시각). 저장할 때마다 여기만 바꾼다.
  const [saved, setSaved] = useState(draft);
  const [tab, setTab] = useState<"EDIT" | "PREVIEW">("EDIT");
  const firstPlan = detail.portfolio.currentPlan === null;
  const change = (patch: Partial<FormState>) => {
    setForm((current) => ({ ...current, ...patch }));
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

  const save = useMutation({
    mutationFn: () => savePlanDraft(portfolioId, saved.version, toInput(form, restoredFrom ?? undefined)),
    onSuccess: (result) => {
      setSaved(result);
      setDirty(false);
      queryClient.setQueryData(["plan-draft", portfolioId], result);
      onRestoreHandled();
    },
  });
  const publish = useMutation({
    mutationFn: async () => {
      onPublishResult(null);
      // 편집한 내용이 있으면 먼저 저장하고, 저장된 그 초안을 발행한다.
      let current = saved;
      if (dirty) {
        current = await savePlanDraft(portfolioId, saved.version, toInput(form, restoredFrom ?? undefined));
        // 저장까지는 됐다. 발행이 거절돼도 입력 내용과 새 버전은 그대로 둔다.
        setSaved(current);
        setDirty(false);
        queryClient.setQueryData(["plan-draft", portfolioId], current);
      }
      return publishPlan(portfolioId, current.version);
    },
    onSuccess: async (published) => {
      await queryClient.invalidateQueries({ queryKey: ["plan-draft", portfolioId] });
      await queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
      await queryClient.invalidateQueries({ queryKey: ["plans", portfolioId] });
      await navigate(`/portfolios/${portfolioId}/plans/${published.versionNumber}/report`);
    },
    onError: (error) => onPublishResult(errorMessage(error)),
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };

  const bodyLength = Array.from(form.markdown).length;
  const outline = outlineOf(form.markdown);
  const addTarget = (row: TargetRow) => {
    if (!form.targets.some((target) => target.key === row.key)) {
      change({ targets: [...form.targets, row] });
    }
  };
  const updateTarget = (key: string, patch: Partial<TargetRow>) =>
    change({ targets: form.targets.map((target) => (target.key === key ? { ...target, ...patch } : target)) });

  return (
    <>
      {restoredFrom !== null && (
        <p className="form-info" role="status">
          계획 v{restoredFrom}의 내용을 불러왔습니다. 아직 저장되지 않았습니다. 저장해야 초안이 되고, 자동으로 발행되지 않습니다.
        </p>
      )}
      {saved.aiWritten && (
        <p className="form-info" role="note">
          AI가 쓴 초안입니다. 비중과 내용을 읽고 고친 뒤 직접 발행해 주세요.
        </p>
      )}
      <div role="tablist" aria-label="편집 방식" className="tabs">
        <button type="button" role="tab" aria-selected={tab === "EDIT"} onClick={() => setTab("EDIT")}>
          편집
        </button>
        <button type="button" role="tab" aria-selected={tab === "PREVIEW"} onClick={() => setTab("PREVIEW")}>
          리포트 미리보기
        </button>
      </div>

      {tab === "PREVIEW" ? (
        // 미리보기는 지금 편집 중인 내용을 이 브라우저에서만 그린다. 서버에 보내지 않는다.
        <ReportLayout
          draftPreview
          title={form.title}
          summary={form.summary}
          facts={[
            ["포트폴리오", detail.portfolio.name],
            ["계획 버전", "초안"],
            ["발행", "초안"],
            ["예상 읽기 시간", `약 ${readingMinutes(form.markdown)}분`],
          ]}
          outline={outline}
          markdown={form.markdown}
          beforeBody={
            <TargetTable
              targets={form.targets.map((target) => ({
                key: target.key,
                kind: target.key.startsWith("CASH:") ? "CASH" : "SECURITY",
                instrumentId: null,
                symbol: null,
                name: null,
                currency: null,
                label: target.label,
                targetWeightPct: target.weight,
                tolerancePp: target.tolerance === "" ? form.defaultTolerance : target.tolerance,
              }))}
            />
          }
        />
      ) : (
        <form onSubmit={submit} aria-label="투자 논리 리포트 작성">
          <div className="form-grid">
            <label>
              리포트 제목 (발행 시 필수, 120자)
              <input value={form.title} maxLength={120} onChange={(event) => change({ title: event.target.value })} />
            </label>
            <label>
              요약 (선택, 300자)
              <input value={form.summary} maxLength={300} onChange={(event) => change({ summary: event.target.value })} />
            </label>
          </div>

          <fieldset>
            <legend>목표 비중</legend>
            <p className="hint">
              합계가 정확히 100%여야 발행할 수 있습니다(현금 포함). 합계가 맞지 않아도 저장은 됩니다. 목표 비중 표는 리포트에
              자동으로 들어갑니다.
            </p>
            {form.targets.length === 0 && <p className="empty">아직 목표 항목이 없습니다. 아래에서 추가해 주세요.</p>}
            {form.targets.length > 0 && (
              <div className="table-scroll">
                <table className="target-table">
                  <thead>
                    <tr>
                      <th scope="col">항목</th>
                      <th scope="col">목표 비중</th>
                      <th scope="col">허용 이탈폭 (비우면 기본값)</th>
                      <th scope="col">
                        <span className="visually-hidden">동작</span>
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    {form.targets.map((target) => (
                      <tr key={target.key}>
                        <th scope="row">{target.label}</th>
                        <td>
                          <span className="unit-input">
                            <input
                              aria-label={`${target.label} 목표 비중`}
                              inputMode="decimal"
                              value={target.weight}
                              onChange={(event) => updateTarget(target.key, { weight: event.target.value })}
                            />
                            %
                          </span>
                        </td>
                        <td>
                          <span className="unit-input">
                            <input
                              aria-label={`${target.label} 허용 이탈폭`}
                              inputMode="decimal"
                              placeholder={form.defaultTolerance}
                              value={target.tolerance}
                              onChange={(event) => updateTarget(target.key, { tolerance: event.target.value })}
                            />
                            %p
                          </span>
                        </td>
                        <td>
                          <button
                            type="button"
                            className="link"
                            onClick={() => change({ targets: form.targets.filter((row) => row.key !== target.key) })}
                          >
                            빼기
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
            <p className="summary-line">
              {/* 합계는 서버가 계산한다. 고친 뒤에는 옛 합계를 보여 주지 않고 저장해서 확인하게 한다. */}
              {dirty ? (
                <>
                  <span>합계는 저장하면 계산합니다.</span>
                  <button type="submit" className="link" disabled={save.isPending || publish.isPending}>
                    저장하고 합계 보기
                  </button>
                </>
              ) : (
                <span>
                  합계 <strong>{formatPct(saved.targetWeightSum)}%</strong>
                </span>
              )}
            </p>
            <div className="target-add">
              <InstrumentTargetAdder onAdd={addTarget} />
              <CashTargetAdder added={form.targets.map((target) => target.key)} onAdd={addTarget} />
              <div>
                <label className="field-label" htmlFor="default-tolerance">
                  기본 허용 이탈폭
                </label>
                <span className="unit-input">
                  <input
                    id="default-tolerance"
                    inputMode="decimal"
                    value={form.defaultTolerance}
                    onChange={(event) => change({ defaultTolerance: event.target.value })}
                  />
                  %p
                </span>
              </div>
            </div>
          </fieldset>

          <label>
            본문 (Markdown, 제목은 ##부터)
            <textarea
              rows={18}
              value={form.markdown}
              onChange={(event) => change({ markdown: event.target.value })}
              aria-describedby="thesis-count"
            />
          </label>
          <p id="thesis-count" className={bodyLength > BODY_MAX ? "form-error" : "hint"}>
            {bodyLength.toLocaleString("ko-KR")} / {BODY_MAX.toLocaleString("ko-KR")}자 · 개요:{" "}
            {outline.length === 0 ? "제목 없음" : outline.map((entry) => entry.text).join(" · ")}
          </p>

          <label>
            변경 사유 {firstPlan ? "(첫 발행은 비워도 됩니다)" : "(5~500자, 발행 시 필수)"}
            <input value={form.reason} maxLength={500} onChange={(event) => change({ reason: event.target.value })} />
          </label>

          <div className="actions">
            <button type="submit" disabled={save.isPending || publish.isPending || !dirty}>
              초안 저장
            </button>
            <button type="button" disabled={save.isPending || publish.isPending} onClick={() => publish.mutate()}>
              발행
            </button>
            <span className="hint">
              마지막 저장 {formatDateTime(saved.updatedAt)}
              {saved.basePlanVersionNumber !== null && ` · 계획 v${saved.basePlanVersionNumber}에서 이어 씀`}
            </span>
          </div>
          <p className="hint">
            발행하면 목표·허용폭·리포트·사유가 하나의 계획 버전으로 저장되고 그 뒤로는 고칠 수 없습니다. 고치려면 새 버전을
            발행합니다. <Link to={`/portfolios/${portfolioId}/history`}>이전 버전 보기</Link>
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

const CASH_CURRENCIES = ["KRW", "USD"];

function CashTargetAdder({ added, onAdd }: { added: string[]; onAdd: (row: TargetRow) => void }) {
  return (
    <div role="group" aria-labelledby="cash-target-label">
      <span id="cash-target-label" className="field-label">
        현금 추가
      </span>
      <div className="cash-buttons">
        {CASH_CURRENCIES.map((currency) => (
          <button
            key={currency}
            type="button"
            className="secondary"
            aria-label={`현금 (${currency}) 추가`}
            disabled={added.includes(`CASH:${currency}`)}
            onClick={() => onAdd({ key: `CASH:${currency}`, label: `현금 (${currency})`, weight: "0", tolerance: "" })}
          >
            + {currency}
          </button>
        ))}
      </div>
    </div>
  );
}

/** 미보유 종목도 카탈로그에 있으면 목표에 넣을 수 있다. */
function InstrumentTargetAdder({ onAdd }: { onAdd: (row: TargetRow) => void }) {
  const [query, setQuery] = useState("");
  const results = useQuery({
    queryKey: ["instruments", query],
    queryFn: () => searchInstruments(query),
    enabled: query.trim().length >= 1,
  });
  const add = (instrument: Instrument) => {
    onAdd({ key: `SECURITY:${instrument.id}`, label: `${instrument.name} (${instrument.symbol})`, weight: "0", tolerance: "" });
    setQuery("");
  };
  return (
    <div>
      <label className="field-label" htmlFor="target-search">
        종목 추가
      </label>
      <input
        id="target-search"
        value={query}
        placeholder="종목명 또는 코드"
        autoComplete="off"
        onChange={(event) => setQuery(event.target.value)}
        // 검색하다 누른 Enter로 초안이 저장되지 않게 한다.
        onKeyDown={(event) => event.key === "Enter" && event.preventDefault()}
      />
      {results.data && query.trim() !== "" && (
        <ul className="choices">
          {results.data.length === 0 && <li className="muted">찾는 종목이 없습니다.</li>}
          {results.data.map((instrument) => (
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
