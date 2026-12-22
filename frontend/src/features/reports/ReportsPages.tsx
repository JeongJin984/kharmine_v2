import { useQuery } from "@tanstack/react-query";
import { Link, useParams, useSearchParams } from "react-router";
import { listPortfolios } from "../../api/portfolios";
import { listAllReports, listPortfolioReports, reportListParams, reportListQuery } from "../../api/reports";
import { formatDate } from "../../shared/format";
import { PORTFOLIOS_KEY } from "../portfolios/PortfoliosPage";
import { PortfolioShell } from "../portfolios/PortfolioShell";
import { REPORTS_KEY, ReportList } from "./ReportList";

/** S16 포트폴리오 리포트 목록: 맨 위 고정 = 현재 계획의 투자 논리, 그 아래 추가 리포트. */
export function PortfolioReportsPage() {
  const { portfolioId = "" } = useParams();
  const [search] = useSearchParams();
  const params = reportListParams(search);
  // 고정 카드는 목록 응답(첫 쪽)에 함께 온다. 목록과 같은 쿼리 키를 써서 한 번만 불러온다.
  const list = useQuery({
    queryKey: [...REPORTS_KEY, `portfolio:${portfolioId}`, reportListQuery(params)],
    queryFn: () => listPortfolioReports(portfolioId, params),
    retry: false,
  });
  return (
    <PortfolioShell portfolioId={portfolioId}>
      {(detail) => {
        const readOnly = detail.portfolio.status === "ARCHIVED";
        const pinned = list.data?.pinned ?? null;
        return (
          <>
            <div className="toolbar">
              <span className="muted">포트폴리오당 추가 리포트 100개까지 · 본인만 볼 수 있습니다.</span>
              {!readOnly && <Link to={`/portfolios/${portfolioId}/reports/new`}>+ 새 리포트</Link>}
            </div>
            {pinned && (
              <section className="card" aria-label="투자 논리 리포트">
                <p className="muted">
                  고정 · 투자 논리 · 계획 v{pinned.versionNumber} · {formatDate(pinned.effectiveFrom)} 발행 · 약 {pinned.readingMinutes}분
                </p>
                <p>
                  <Link to={`/portfolios/${portfolioId}/plans/${pinned.versionNumber}/report`}>
                    <strong>{pinned.title}</strong>
                  </Link>
                </p>
                {pinned.summary && <p>{pinned.summary}</p>}
              </section>
            )}
            <ReportList
              scopeKey={`portfolio:${portfolioId}`}
              load={(listParams) => listPortfolioReports(portfolioId, listParams)}
              readOnly={readOnly}
              emptyAction={!readOnly && <Link to={`/portfolios/${portfolioId}/reports/new`}>첫 리포트 쓰기</Link>}
            />
          </>
        );
      }}
    </PortfolioShell>
  );
}

/** S19 내 전체 리포트: 모든 포트폴리오의 추가 리포트. 포트폴리오로도 거른다. */
export function AllReportsPage() {
  const portfolios = useQuery({ queryKey: PORTFOLIOS_KEY, queryFn: listPortfolios });
  return (
    <main>
      <h1>리포트</h1>
      <p className="muted">
        내 모든 포트폴리오의 추가 리포트입니다. 투자 논리 리포트는 각 포트폴리오에서 봅니다. <Link to="/settings/tags">태그 관리</Link>
      </p>
      <ReportList scopeKey="all" load={listAllReports} portfolios={portfolios.data ?? []} />
    </main>
  );
}
