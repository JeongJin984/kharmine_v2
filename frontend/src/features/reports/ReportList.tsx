import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { type Instrument, searchInstruments } from "../../api/ledger";
import type { Portfolio } from "../../api/portfolios";
import {
  type ReportItem,
  type ReportList as ReportListData,
  type ReportListParams,
  deleteReport,
  listTags,
  reportListParams,
  reportListQuery,
  updateReport,
} from "../../api/reports";
import { formatDate } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";

export const REPORTS_KEY = ["reports"] as const;

/**
 * 리포트 목록 (S16·S19 공통). 필터·정렬·쪽 위치가 주소의 쿼리에 남아 새로 고침·뒤로 가기에도 유지된다.
 * 필터나 정렬을 바꾸면 첫 쪽으로 돌아간다. 전체 건수와 쪽 번호는 보여 주지 않는다.
 */
export function ReportList({
  scopeKey,
  load,
  portfolios,
  readOnly = false,
  emptyAction,
}: {
  scopeKey: string;
  load: (params: ReportListParams) => Promise<ReportListData>;
  /** 전체 목록에서만: 포트폴리오 필터와 열을 보여 준다. */
  portfolios?: Portfolio[];
  readOnly?: boolean;
  emptyAction?: React.ReactNode;
}) {
  const queryClient = useQueryClient();
  const [search, setSearch] = useSearchParams();
  const params = reportListParams(search);
  const list = useQuery({
    queryKey: [...REPORTS_KEY, scopeKey, reportListQuery(params)],
    queryFn: () => load(params),
    retry: false,
  });
  const tags = useQuery({ queryKey: ["report-tags", "all"], queryFn: () => listTags() });
  const [deleting, setDeleting] = useState<ReportItem | null>(null);

  /** 조건을 바꾸면 cursor를 지워 첫 쪽으로 간다. */
  const change = (patch: Partial<ReportListParams>) => {
    setSearch(new URLSearchParams(reportListQuery({ ...params, ...patch, cursor: null })));
  };
  const goTo = (cursor: string | null) => {
    setSearch(new URLSearchParams(reportListQuery({ ...params, cursor })));
  };
  const refresh = () => {
    setDeleting(null);
    return queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
  };
  const archive = useMutation({
    mutationFn: (report: ReportItem) => updateReport(report, { status: report.status === "ACTIVE" ? "ARCHIVED" : "ACTIVE" }),
    onSuccess: refresh,
  });
  const remove = useMutation({ mutationFn: deleteReport, onSuccess: refresh });

  const selectedTags = params.tags;
  const tagName = (tagId: string) => tags.data?.find((tag) => tag.tagId === tagId)?.name ?? "태그";
  const filtering = selectedTags.length > 0 || params.instrumentId !== null || params.portfolioIds.length > 0;
  const showPortfolio = portfolios !== undefined;

  return (
    <section aria-label="리포트 목록">
      <div role="tablist" aria-label="리포트 상태" className="tabs">
        <button type="button" role="tab" aria-selected={params.status === "ACTIVE"} onClick={() => change({ status: "ACTIVE" })}>
          활성
        </button>
        <button type="button" role="tab" aria-selected={params.status === "ARCHIVED"} onClick={() => change({ status: "ARCHIVED" })}>
          보관됨
        </button>
      </div>

      <div className="toolbar" role="group" aria-label="필터">
        <span className="inline">
          {selectedTags.map((tagId) => (
            <span key={tagId} className="chip">
              #{tagName(tagId)}{" "}
              <button
                type="button"
                className="link"
                aria-label={`${tagName(tagId)} 태그 필터 빼기`}
                onClick={() => change({ tags: selectedTags.filter((id) => id !== tagId) })}
              >
                ×
              </button>
            </span>
          ))}
          <select
            aria-label="태그 필터 추가"
            value=""
            onChange={(event) => event.target.value && change({ tags: [...selectedTags, event.target.value] })}
            disabled={selectedTags.length >= 10}
          >
            <option value="">태그로 거르기…</option>
            {(tags.data ?? [])
              .filter((tag) => !selectedTags.includes(tag.tagId))
              .map((tag) => (
                <option key={tag.tagId} value={tag.tagId}>
                  #{tag.name} ({tag.reportCount ?? 0})
                </option>
              ))}
          </select>
        </span>
        {selectedTags.length > 1 && (
          <label className="inline">
            태그 조건
            <select value={params.tagMatch} onChange={(event) => change({ tagMatch: event.target.value === "ANY" ? "ANY" : "ALL" })}>
              <option value="ALL">모두 포함</option>
              <option value="ANY">하나라도 포함</option>
            </select>
          </label>
        )}
        <InstrumentFilter instrumentId={params.instrumentId} onChange={(instrumentId) => change({ instrumentId })} />
        {showPortfolio && (
          <label className="inline">
            포트폴리오
            <select
              value={params.portfolioIds[0] ?? ""}
              onChange={(event) => change({ portfolioIds: event.target.value ? [event.target.value] : [] })}
            >
              <option value="">전체</option>
              {portfolios.map((portfolio) => (
                <option key={portfolio.portfolioId} value={portfolio.portfolioId}>
                  {portfolio.name}
                </option>
              ))}
            </select>
          </label>
        )}
        <label className="inline">
          정렬
          <select value={params.sort} onChange={(event) => change({ sort: event.target.value as ReportListParams["sort"] })}>
            <option value="-publishedAt">최근 발행순</option>
            <option value="-updatedAt">최근 수정순</option>
            <option value="title">제목순</option>
          </select>
        </label>
        {filtering && (
          <button type="button" className="link" onClick={() => change({ tags: [], instrumentId: null, portfolioIds: [], tagMatch: "ALL" })}>
            필터 지우기
          </button>
        )}
      </div>

      {list.isPending && <p role="status">불러오는 중…</p>}
      {list.isError && (
        <p className="form-error" role="alert">
          {errorMessage(list.error)}{" "}
          <button type="button" className="link" onClick={() => (params.cursor ? goTo(null) : void list.refetch())}>
            {params.cursor ? "첫 쪽으로" : "다시 시도"}
          </button>
        </p>
      )}
      {[archive, remove].map(
        (mutation, index) =>
          mutation.isError && (
            <p key={index} className="form-error" role="alert">
              {errorMessage(mutation.error)}
            </p>
          ),
      )}
      {list.data && list.data.items.length === 0 && (
        <p className="empty">
          {filtering ? "조건에 맞는 리포트가 없습니다." : params.status === "ARCHIVED" ? "보관된 리포트가 없습니다." : "아직 추가 리포트가 없습니다."}{" "}
          {!filtering && params.status === "ACTIVE" && emptyAction}
        </p>
      )}
      {list.data && list.data.items.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">제목</th>
                <th scope="col">태그</th>
                {showPortfolio && <th scope="col">포트폴리오</th>}
                <th scope="col">최근 발행</th>
                <th scope="col">작성 당시 계획</th>
                <th scope="col">초안</th>
                <th scope="col">
                  <span className="visually-hidden">동작</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {list.data.items.map((report) => (
                <tr key={report.reportId}>
                  <td>
                    <Link to={`/portfolios/${report.portfolioId}/reports/${report.reportId}`}>{report.title || "(제목 없음)"}</Link>
                    {report.summary && <div className="muted">{report.summary}</div>}
                  </td>
                  <td>
                    {report.tags.map((tag) => (
                      <button key={tag.tagId} type="button" className="link chip" onClick={() => change({ tags: [tag.tagId] })}>
                        #{tag.name}
                      </button>
                    ))}
                  </td>
                  {showPortfolio && (
                    <td>
                      <Link to={`/portfolios/${report.portfolioId}`}>{report.portfolioName}</Link>
                    </td>
                  )}
                  <td>
                    {report.latestRevisionNumber === null
                      ? "(발행 전)"
                      : `${formatDate(report.latestPublishedAt)} · r${report.latestRevisionNumber}`}
                  </td>
                  <td>{report.planVersionNumberAtPublish === null ? "–" : `v${report.planVersionNumberAtPublish}`}</td>
                  <td>{report.latestRevisionNumber === null ? "초안만" : report.hasUnpublishedDraft ? "초안 있음" : ""}</td>
                  <td>
                    {!readOnly && (
                      <span className="actions">
                        <Link to={`/portfolios/${report.portfolioId}/reports/${report.reportId}/edit`}>편집</Link>
                        <button type="button" className="link" disabled={archive.isPending} onClick={() => archive.mutate(report)}>
                          {report.status === "ACTIVE" ? "보관" : "보관 해제"}
                        </button>
                        <button type="button" className="link" onClick={() => setDeleting(report)}>
                          삭제
                        </button>
                      </span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {deleting && (
        <div className="card" role="alertdialog" aria-label="삭제 확인">
          <p>
            &ldquo;{deleting.title || "(제목 없음)"}&rdquo;를 삭제합니다. 모든 리비전과 초안이 지워지고 <strong>되돌릴 수 없습니다.</strong>
          </p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setDeleting(null)}>
              취소
            </button>
            <button type="button" disabled={remove.isPending} onClick={() => remove.mutate(deleting)}>
              영구 삭제
            </button>
          </div>
        </div>
      )}

      <nav className="toolbar" aria-label="쪽 이동">
        <label className="inline">
          쪽당
          <select value={params.limit} onChange={(event) => change({ limit: Number(event.target.value) as 10 | 20 | 50 })}>
            <option value={10}>10</option>
            <option value={20}>20</option>
            <option value={50}>50</option>
          </select>
        </label>
        <button type="button" className="secondary" disabled={!list.data?.prevCursor} onClick={() => goTo(list.data?.prevCursor ?? null)}>
          ‹ 이전
        </button>
        <button type="button" className="secondary" disabled={!list.data?.nextCursor} onClick={() => goTo(list.data?.nextCursor ?? null)}>
          다음 ›
        </button>
      </nav>
    </section>
  );
}

function InstrumentFilter({ instrumentId, onChange }: { instrumentId: string | null; onChange: (id: string | null) => void }) {
  const [query, setQuery] = useState("");
  const results = useQuery({
    queryKey: ["instruments", query],
    queryFn: () => searchInstruments(query),
    enabled: query.trim() !== "",
  });
  if (instrumentId) {
    return (
      <span className="chip">
        관련 종목으로 거르는 중{" "}
        <button type="button" className="link" aria-label="관련 종목 필터 빼기" onClick={() => onChange(null)}>
          ×
        </button>
      </span>
    );
  }
  const pick = (instrument: Instrument) => {
    onChange(instrument.id);
    setQuery("");
  };
  return (
    <span className="inline">
      <input aria-label="관련 종목으로 거르기" placeholder="관련 종목" value={query} onChange={(event) => setQuery(event.target.value)} />
      {results.data && query.trim() !== "" && (
        <ul className="choices">
          {results.data.slice(0, 6).map((instrument) => (
            <li key={instrument.id}>
              <button type="button" className="link" onClick={() => pick(instrument)}>
                {instrument.name} ({instrument.symbol})
              </button>
            </li>
          ))}
        </ul>
      )}
    </span>
  );
}
