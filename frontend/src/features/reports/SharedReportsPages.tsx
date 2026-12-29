import { useQuery } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useParams, useSearchParams } from "react-router";
import {
  type SharedReport,
  type SharedReportParams,
  fetchSharedReport,
  listSharedReports,
  listSharedTags,
  sharedReportParams,
  sharedReportQuery,
} from "../../api/reports";
import { formatDate, formatDateTime } from "../../shared/format";
import { TagSearch } from "../../shared/TagSearch";
import { ReportLayout } from "../../shared/markdown/ReportLayout";
import { errorCode, errorMessage } from "../auth/formHelpers";
import { InstrumentFilter } from "./InstrumentFilter";
import { SHARED_REPORTS_KEY } from "./keys";

function Author({ report }: { report: SharedReport }) {
  return (
    <>
      {report.author.nickname}
      {report.mine && " "}
      {report.mine && <span className="chip">내 리포트</span>}
    </>
  );
}

/** S19 리포트: 회원들이 공개한 추가 리포트. 종목·태그·포트폴리오 이름(또는 리포트 제목)으로 찾고, 조건은 주소에 남는다. */
export function SharedReportsPage() {
  const [search, setSearch] = useSearchParams();
  const params = sharedReportParams(search);
  const query = sharedReportQuery(params);
  const list = useQuery({
    queryKey: [...SHARED_REPORTS_KEY, query],
    queryFn: () => listSharedReports(params),
    retry: false,
  });
  /** 조건을 바꾸면 첫 쪽으로 간다. */
  const change = (patch: Partial<SharedReportParams>) =>
    setSearch(new URLSearchParams(sharedReportQuery({ ...params, cursor: null, ...patch })));
  const filtering = params.q !== null || params.tag !== null || params.instrumentId !== null;
  const items = list.data?.items ?? [];
  const instrumentName =
    items.flatMap((item) => item.instruments).find((instrument) => instrument.instrumentId === params.instrumentId)?.name ?? null;

  return (
    <main>
      <h1>리포트</h1>
      <p className="muted">
        회원들이 공개한 리포트입니다. 투자 추천이 아닙니다. 내가 쓴 리포트는 <Link to="/my/reports">내 리포트</Link>에서 관리하고 공개합니다.
      </p>
      <div className="toolbar bar" role="group" aria-label="리포트 찾기">
        <InstrumentFilter
          label="종목 검색"
          instrumentId={params.instrumentId}
          instrumentName={instrumentName}
          onChange={(instrumentId) => change({ instrumentId })}
        />
        {/* 주소가 바뀌면(뒤로 가기, 태그 칩) 입력칸도 그 값으로 다시 연다. */}
        <SearchForm key={`${params.tag ?? ""}|${params.q ?? ""}`} params={params} onSearch={change} />
        <label className="inline">
          정렬
          <select value={params.sort} onChange={(event) => change({ sort: event.target.value === "title" ? "title" : "-publishedAt" })}>
            <option value="-publishedAt">최근 발행순</option>
            <option value="title">제목순</option>
          </select>
        </label>
        {filtering && (
          <button type="button" className="link" onClick={() => change({ q: null, tag: null, instrumentId: null })}>
            검색 지우기
          </button>
        )}
      </div>

      {list.isPending && <p role="status">불러오는 중…</p>}
      {list.isError && (
        <p className="form-error" role="alert">
          {errorMessage(list.error)}{" "}
          <button type="button" className="link" onClick={() => (params.cursor ? change({}) : void list.refetch())}>
            {params.cursor ? "첫 쪽으로" : "다시 시도"}
          </button>
        </p>
      )}
      {list.data && items.length === 0 && (
        <p className="empty">{filtering ? "조건에 맞는 리포트가 없습니다." : "아직 공개된 리포트가 없습니다."}</p>
      )}
      {items.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">제목</th>
                <th scope="col">관련 종목</th>
                <th scope="col">태그</th>
                <th scope="col">포트폴리오</th>
                <th scope="col">작성자</th>
                <th scope="col">발행</th>
              </tr>
            </thead>
            <tbody>
              {items.map((report) => (
                <tr key={report.reportId}>
                  <td>
                    <Link to={`/reports/${report.reportId}`}>{report.title}</Link>
                    {report.summary && <div className="muted">{report.summary}</div>}
                  </td>
                  <td>
                    {report.instruments.map((instrument) => (
                      <button
                        key={instrument.instrumentId}
                        type="button"
                        className="link chip"
                        onClick={() => change({ instrumentId: instrument.instrumentId })}
                      >
                        {instrument.name}
                      </button>
                    ))}
                  </td>
                  <td>
                    {report.tags.map((tag) => (
                      <button key={tag} type="button" className="link chip" onClick={() => change({ tag })}>
                        #{tag}
                      </button>
                    ))}
                  </td>
                  <td>{report.portfolioName}</td>
                  <td>
                    <Author report={report} />
                  </td>
                  <td>{formatDate(report.publishedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <nav className="toolbar bar" aria-label="쪽 이동">
        <button
          type="button"
          className="secondary"
          disabled={!list.data?.prevCursor}
          onClick={() => change({ cursor: list.data?.prevCursor ?? null })}
        >
          ‹ 이전
        </button>
        <button
          type="button"
          className="secondary"
          disabled={!list.data?.nextCursor}
          onClick={() => change({ cursor: list.data?.nextCursor ?? null })}
        >
          다음 ›
        </button>
      </nav>
    </main>
  );
}

function SearchForm({ params, onSearch }: { params: SharedReportParams; onSearch: (patch: Partial<SharedReportParams>) => void }) {
  const [tag, setTag] = useState(params.tag ?? "");
  const [q, setQ] = useState(params.q ?? "");
  const submit = (event: FormEvent) => {
    event.preventDefault();
    onSearch({ tag: tag.trim() || null, q: q.trim() || null });
  };
  return (
    <form className="inline" role="search" aria-label="태그·제목 검색" onSubmit={submit}>
      <TagSearch
        value={tag}
        onChange={setTag}
        onPick={(name) => onSearch({ tag: name, q: q.trim() || null })}
        scope="shared-report-tags"
        load={listSharedTags}
      />
      <input
        aria-label="포트폴리오·리포트 제목 검색"
        placeholder="포트폴리오·리포트 제목"
        maxLength={120}
        value={q}
        onChange={(event) => setQ(event.target.value)}
      />
      <button type="submit" className="secondary">
        검색
      </button>
    </form>
  );
}

/** S23 공개 리포트 뷰어: 최신 발행본만 읽는다. 작성자의 계좌·보유·계획은 나오지 않는다. */
export function SharedReportPage() {
  const { reportId = "" } = useParams();
  const report = useQuery({
    queryKey: [...SHARED_REPORTS_KEY, "detail", reportId],
    queryFn: () => fetchSharedReport(reportId),
    retry: false,
  });
  if (report.isPending) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (report.isError) {
    const gone = errorCode(report.error) === "RESOURCE_NOT_FOUND";
    return (
      <main>
        <p className="form-error" role="alert">
          {gone ? "공개된 리포트가 아니거나 볼 수 없는 리포트입니다." : errorMessage(report.error)}{" "}
          {!gone && (
            <button type="button" className="link" onClick={() => void report.refetch()}>
              다시 시도
            </button>
          )}
        </p>
        <p>
          <Link to="/reports">리포트 목록으로</Link>
        </p>
      </main>
    );
  }
  const { report: meta, bodyMarkdown, outline, readingMinutes } = report.data;
  return (
    <main className="report-page">
      <nav className="toolbar bar no-print" aria-label="리포트 이동">
        <Link to="/reports">리포트 목록</Link>
        <button type="button" className="secondary" onClick={() => window.print()}>
          인쇄
        </button>
      </nav>
      <ReportLayout
        title={meta.title}
        summary={meta.summary}
        facts={[
          ["작성자", <Author key="a" report={meta} />],
          ["포트폴리오", meta.portfolioName],
          [
            "태그",
            meta.tags.length === 0
              ? "–"
              : meta.tags.map((tag) => (
                  <Link key={tag} className="chip" to={`/reports?tag=${encodeURIComponent(tag)}`}>
                    #{tag}
                  </Link>
                )),
          ],
          ["발행", formatDateTime(meta.publishedAt)],
          ["예상 읽기 시간", `약 ${readingMinutes}분`],
        ]}
        outline={outline}
        markdown={bodyMarkdown}
        afterBody={
          meta.instruments.length > 0 && (
            <section aria-label="관련 종목">
              <h2>관련 종목</h2>
              <ul>
                {meta.instruments.map((instrument) => (
                  <li key={instrument.instrumentId}>
                    <Link to={`/reports?instrumentId=${instrument.instrumentId}`}>
                      {instrument.name} ({instrument.symbol})
                    </Link>{" "}
                    · {instrument.market}
                  </li>
                ))}
              </ul>
            </section>
          )
        }
      />
      <p className="muted no-print">작성자가 공개한 글이며 투자 추천이 아닙니다.</p>
    </main>
  );
}
