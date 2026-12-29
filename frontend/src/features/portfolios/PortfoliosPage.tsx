import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useLocation, useNavigate } from "react-router";
import { createPortfolio, listPortfolios } from "../../api/portfolios";
import { KindBadge } from "../../shared/AccountKind";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { ReturnRate } from "../../shared/Drift";
import { CALCULATION_LABEL, PORTFOLIO_STATUS_LABEL, formatDateTime, formatKrw } from "../../shared/format";
import { AccountImportButton } from "../accounts/AccountImport";
import { errorMessage } from "../auth/formHelpers";

export const PORTFOLIOS_KEY = [...PRICED_DATA_KEY, "portfolios"] as const;

/** S06 포트폴리오 목록: 진행 중/보관 탭, 새 포트폴리오. 보관하지 않은 것은 20개까지다. */
export function PortfoliosPage() {
  const [tab, setTab] = useState<"OPEN" | "ARCHIVED">("OPEN");
  const portfolios = useQuery({ queryKey: PORTFOLIOS_KEY, queryFn: listPortfolios });
  const shown = (portfolios.data ?? []).filter((p) => (tab === "ARCHIVED") === (p.status === "ARCHIVED"));

  return (
    <main>
      <div className="title-with-action">
        <h1>포트폴리오</h1>
        <AccountImportButton />
      </div>
      <p className="muted">
        계좌와 상관없이 목적별로 자산을 묶습니다. 보관하지 않은 포트폴리오는 20개까지 만들 수 있습니다.
      </p>
      <CreatePortfolioForm />

      <div role="tablist" aria-label="포트폴리오 상태" className="tabs">
        <button type="button" role="tab" aria-selected={tab === "OPEN"} onClick={() => setTab("OPEN")}>
          진행 중
        </button>
        <button type="button" role="tab" aria-selected={tab === "ARCHIVED"} onClick={() => setTab("ARCHIVED")}>
          보관됨
        </button>
      </div>

      {portfolios.isPending && <p role="status">불러오는 중…</p>}
      {portfolios.isError && (
        <p className="form-error" role="alert">
          {errorMessage(portfolios.error)}{" "}
          <button type="button" className="link" onClick={() => void portfolios.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {portfolios.data && shown.length === 0 && (
        <p className="empty">
          {tab === "OPEN" ? "아직 포트폴리오가 없습니다. 위에서 첫 포트폴리오를 만들어 보세요." : "보관된 포트폴리오가 없습니다."}
        </p>
      )}
      {shown.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">이름</th>
                <th scope="col">상태</th>
                <th scope="col">계획 버전</th>
                <th scope="col" className="num">
                  총액(KRW)
                </th>
                <th scope="col" className="num">
                  수익률
                </th>
                <th scope="col" className="num">
                  허용 초과
                </th>
                <th scope="col">평가 시각</th>
              </tr>
            </thead>
            <tbody>
              {shown.map((portfolio) => (
                <tr key={portfolio.portfolioId}>
                  <td>
                    <Link to={`/portfolios/${portfolio.portfolioId}`}>{portfolio.name}</Link> <KindBadge kind={portfolio.kind} />
                  </td>
                  <td><span className={portfolio.status === "ACTIVE" ? "badge good" : "badge"}>{PORTFOLIO_STATUS_LABEL[portfolio.status]}</span></td>
                  <td>{portfolio.currentPlan ? `v${portfolio.currentPlan.versionNumber}` : "–"}</td>
                  <td className="num">
                    {portfolio.valuation.totalValueKrw === null
                      ? CALCULATION_LABEL[portfolio.valuation.calculationStatus]
                      : formatKrw(portfolio.valuation.totalValueKrw)}
                  </td>
                  <td className="num">
                    <ReturnRate value={portfolio.valuation.returnPct} />
                  </td>
                  <td className="num">{portfolio.currentPlan ? `${portfolio.valuation.outOfBandCount}개` : "–"}</td>
                  <td>{formatDateTime(portfolio.valuation.valuationAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {shown.length > 0 && (
        <p className="muted">
          수익률은 포트폴리오에 담은 단가 대비이며 현금, 환율 변동, 수수료·세금·배당, 이미 판 손익은 넣지 않습니다.
          {shown.some((portfolio) => portfolio.valuation.returnExcludedCount > 0) && " 단가를 모르거나 지원하지 않는 종목은 뺐습니다."}
        </p>
      )}
    </main>
  );
}

function CreatePortfolioForm() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const { hash } = useLocation();
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const create = useMutation({
    mutationFn: () => createPortfolio({ name, description: description || undefined }),
    onSuccess: async (created) => {
      await queryClient.invalidateQueries({ queryKey: PORTFOLIOS_KEY });
      await navigate(`/portfolios/${created.portfolioId}`);
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    create.mutate();
  };
  return (
    <form id="new" className="card form-grid create-portfolio" onSubmit={submit} aria-label="새 포트폴리오">
      <label>
        이름
        <input autoFocus={hash === "#new"} value={name} onChange={(event) => setName(event.target.value)} maxLength={60} required />
      </label>
      <label>
        설명 (선택)
        <input value={description} onChange={(event) => setDescription(event.target.value)} maxLength={500} />
      </label>
      <div className="actions">
        <button type="submit" disabled={create.isPending || name.trim() === ""}>
          새 포트폴리오
        </button>
      </div>
      {create.isError && (
        <p className="form-error" role="alert">
          {errorMessage(create.error)}
        </p>
      )}
    </form>
  );
}
