import { useQuery } from "@tanstack/react-query";
import type { ReactNode } from "react";
import { Link, NavLink } from "react-router";
import { type PortfolioDetail, fetchPortfolio } from "../../api/portfolios";
import { KindBadge } from "../../shared/AccountKind";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { PORTFOLIO_STATUS_LABEL, formatDateTime } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";

/** 시세가 들어간 데이터라 시세 갱신이 끝나면 다시 불러온다(PRICED_DATA_KEY로 시작). */
export function portfolioKey(portfolioId: string, accountId?: string) {
  return [...PRICED_DATA_KEY, "portfolio", portfolioId, accountId ?? ""] as const;
}

/**
 * 포트폴리오 상세 조회. 재계산이 아직 반영되지 않았으면(계획 변경·거래 직후) 잠깐씩 다시 불러온다.
 */
export function usePortfolio(portfolioId: string, accountId?: string) {
  return useQuery({
    queryKey: portfolioKey(portfolioId, accountId),
    queryFn: () => fetchPortfolio(portfolioId, accountId),
    refetchInterval: (query) => (query.state.data?.portfolio.valuation.recalculationPending ? 2000 : false),
  });
}

const TABS: [string, string][] = [
  ["", "개요"],
  ["/allocations", "배정"],
  ["/plan", "투자 논리·계획"],
  ["/reports", "리포트"],
  ["/history", "계획 버전·평가 이력"],
  ["/reviews", "점검 기록"],
];

/** 포트폴리오 화면들의 공통 머리: 이름·상태·계획 버전·평가 시각과 하위 메뉴. */
export function PortfolioShell({
  portfolioId,
  children,
}: {
  portfolioId: string;
  children: (detail: PortfolioDetail) => ReactNode;
}) {
  const detail = usePortfolio(portfolioId);
  if (detail.isPending) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (detail.isError) {
    return (
      <main>
        <p className="form-error" role="alert">
          {errorMessage(detail.error)}{" "}
          <button type="button" className="link" onClick={() => void detail.refetch()}>
            다시 시도
          </button>
        </p>
        <p>
          <Link to="/portfolios">포트폴리오 목록으로</Link>
        </p>
      </main>
    );
  }
  const { portfolio } = detail.data;
  return (
    <main>
      <p className="muted">
        <Link to="/portfolios">포트폴리오</Link> / {portfolio.name}
      </p>
      <div className="title-with-action">
        <h1>{portfolio.name}</h1>
        <KindBadge kind={portfolio.kind} />
      </div>
      <p className="summary-line">
        <span>{PORTFOLIO_STATUS_LABEL[portfolio.status]}</span>
        <span>{portfolio.baseCurrency}</span>
        <span>{portfolio.currentPlan ? `계획 v${portfolio.currentPlan.versionNumber}` : "발행된 계획 없음"}</span>
        <span>평가 {formatDateTime(portfolio.valuation.valuationAt)}</span>
      </p>
      {portfolio.description && <p className="muted">{portfolio.description}</p>}
      {portfolio.status === "ARCHIVED" && (
        <p className="form-info" role="status">
          보관된 포트폴리오입니다. 읽기만 할 수 있습니다.
        </p>
      )}
      <nav className="tabs" aria-label="포트폴리오 메뉴">
        {TABS.map(([suffix, label]) => (
          <NavLink key={suffix} to={`/portfolios/${portfolioId}${suffix}`} end={suffix === ""}>
            {label}
          </NavLink>
        ))}
      </nav>
      {children(detail.data)}
    </main>
  );
}
