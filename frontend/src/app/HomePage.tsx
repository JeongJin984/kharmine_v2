import { useQuery } from "@tanstack/react-query";
import { useRef } from "react";
import { Link } from "react-router";
import { type Account, type Assets, fetchAssets, listAccounts } from "../api/ledger";
import { type Portfolio, listPortfolios } from "../api/portfolios";
import { errorMessage } from "../features/auth/formHelpers";
import { useMe } from "../features/auth/useMe";
import { itemLabel } from "../features/portfolios/PortfolioDetailPage";
import { usePortfolio } from "../features/portfolios/PortfolioShell";
import { PORTFOLIOS_KEY } from "../features/portfolios/PortfoliosPage";
import { Landscape } from "../shared/Landscape";
import { Drift } from "../shared/Drift";
import { KindBadge } from "../shared/AccountKind";
import { MarketBar, PRICED_DATA_KEY } from "../shared/MarketBar";
import { CALCULATION_LABEL, FRESHNESS_LABEL, formatDateTime, formatKrw, formatPct } from "../shared/format";

export function HomePage() {
  const me = useMe();
  const assets = useQuery({ queryKey: [...PRICED_DATA_KEY, "assets", "dashboard"], queryFn: () => fetchAssets() });
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });
  const portfolios = useQuery({
    queryKey: PORTFOLIOS_KEY,
    queryFn: listPortfolios,
    refetchInterval: (query) => query.state.data?.some((p) => p.status !== "ARCHIVED" && p.valuation.recalculationPending)
      ? 2000 : false,
  });
  const open = portfolios.data?.filter((p) => p.status !== "ARCHIVED");
  const firstVisit = accounts.isSuccess && !accounts.data.length && portfolios.isSuccess && portfolios.data.length === 0 &&
    assets.isSuccess && !assets.data.items.length && assets.data.unfilteredSummary.calculationStatus !== "INCOMPLETE";
  if (firstVisit) {
    return (
      <main className="dashboard">
        <h1>{me.data ? `${me.data.nickname} 님, 환영합니다` : "환영합니다"}</h1>
        <MarketBar scope="DASHBOARD" />
        <section className="first-visit">
          <div>
            <h2>아직 계좌가 없습니다</h2>
            <p>첫 계좌를 만들고 보유 자산을 기록해 보세요.<br />직접 기록하거나 실물 증권계좌를 연동할 수 있습니다.</p>
            <Link className="action primary" to="/accounts">계좌 만들기</Link>
          </div>
          <Landscape />
        </section>
        <ol className="setup-steps">
          <li><h3>계좌 만들기</h3>기록용 이름과 기관명을 입력하거나 실물 계좌를 연동하세요. 계좌번호는 필요 없습니다.</li>
          <li><h3>보유 자산 입력</h3>계좌에서 보유 종목과 현금을 직접 입력하면 평가 금액을 볼 수 있습니다.</li>
          <li><h3>포트폴리오 만들기</h3>목적별로 자산을 묶고 목표 비중을 정하면 이탈 폭을 확인할 수 있습니다.</li>
        </ol>
      </main>
    );
  }
  const latest = new Map<string, string>();
  for (const item of assets.data?.items ?? []) {
    if (item.lastEntryDate && item.lastEntryDate > (latest.get(item.accountId) ?? "")) {
      latest.set(item.accountId, item.lastEntryDate);
    }
  }

  return (
    <main className="dashboard">
      <div className="page-title">
        <div>
          <h1>{me.data ? `${me.data.nickname} 님, 환영합니다` : "환영합니다"}</h1>
          <p className="muted">대시보드 · 평가 기준 {formatDateTime(assets.data?.valuedAt)}</p>
        </div>
        <div className="actions">
          <TransactionAction accounts={accounts.data} />
          <Link className="action primary" to="/portfolios#new">포트폴리오 만들기</Link>
        </div>
      </div>
      <MarketBar scope="DASHBOARD" />
      {assets.isPending && <p role="status">자산을 불러오는 중…</p>}
      {assets.isError && <Retry error={assets.error} retry={assets.refetch} />}
      {assets.data && <Metrics assets={assets.data} portfolios={open} count={accounts.data?.length} />}

      <section className="card account-strip">
        <div className="section-heading">
          <h2>계좌</h2>
          <span className="muted">본인 입력 기준 · 최근 보유 입력일</span>
          <Link to="/accounts">계좌 관리</Link>
        </div>
        {accounts.isPending && <p role="status">계좌를 불러오는 중…</p>}
        {accounts.isError && <Retry error={accounts.error} retry={accounts.refetch} />}
        {accounts.data?.length === 0 && (
          <p>아직 계좌가 없습니다. <Link to="/accounts">계좌를 만들고</Link> 보유와 거래를 입력해 보세요.</p>
        )}
        <div className="account-links">
          {accounts.data?.map((account) => (
            <Link key={account.id} to={`/accounts/${account.id}`}>
              {account.name} <KindBadge kind={account.kind} /> <span className="muted">{account.institutionLabel} {latest.get(account.id)}</span>
            </Link>
          ))}
        </div>
      </section>

      <div className="section-heading">
        <h2>포트폴리오</h2>
        <Link to="/portfolios">전체 보기</Link>
      </div>
      {portfolios.isPending && <p role="status">포트폴리오를 불러오는 중…</p>}
      {portfolios.isError && <Retry error={portfolios.error} retry={portfolios.refetch} />}
      {open?.length === 0 && <p className="empty">아직 포트폴리오가 없습니다. <Link to="/portfolios#new">첫 포트폴리오 만들기</Link></p>}
      {open && open.length > 0 && (
        <>
          <div className="portfolio-grid">
            {open.map((p) => <PortfolioCard key={p.portfolioId} portfolio={p} />)}
          </div>
          <DriftSummary portfolios={open} />
        </>
      )}
    </main>
  );
}

function TransactionAction({ accounts }: { accounts?: Account[] }) {
  const picker = useRef<HTMLDialogElement>(null);
  if (!accounts?.length) {
    return <Link className="action" to="/accounts">{accounts ? "계좌 만들기" : "계좌 보기"}</Link>;
  }
  const [first] = accounts;
  if (first && accounts.length === 1) {
    return <Link className="action" to={`/accounts/${first.id}#transaction`}>거래 입력</Link>;
  }
  return (
    <>
      <button type="button" className="secondary action" onClick={() => picker.current?.showModal()}>거래 입력</button>
      <dialog ref={picker} className="account-picker" aria-labelledby="picker-title">
        <h2 id="picker-title">거래를 입력할 계좌 선택</h2>
        {accounts.map((account) => (
          <Link key={account.id} to={`/accounts/${account.id}#transaction`}>
            {account.name} <KindBadge kind={account.kind} /> <span className="muted">{account.institutionLabel}</span>
          </Link>
        ))}
        <button type="button" className="secondary" onClick={() => picker.current?.close()}>취소</button>
      </dialog>
    </>
  );
}

function Retry({ error, retry }: { error: unknown; retry: () => void }) {
  return (
    <p className="form-error" role="alert">
      {errorMessage(error)} <button type="button" className="link" onClick={() => retry()}>다시 시도</button>
    </p>
  );
}

function canCheck(p: Portfolio) {
  const v = p.valuation;
  // 일부 시세가 지연돼도 다른 항목의 이탈은 서버에서 확인될 수 있다.
  return p.currentPlan && !v.recalculationPending && (v.outOfBandCount > 0 ||
    (v.calculationStatus === "COMPLETE" && v.freshness === "FRESH" && !v.excludedAssetSlotIds.length));
}

function Metrics({ assets, portfolios, count }: { assets: Assets; portfolios?: Portfolio[]; count?: number }) {
  const { items, unfilteredSummary: summary } = assets;
  const assigned = items.filter((item) => item.allocationStatus === "ALLOCATED").length;
  const partial = items.filter((item) => item.allocationStatus === "PARTIAL").length;
  const securities = items.filter((item) => item.kind === "SECURITY");
  const fresh = securities.filter((item) => item.freshness === "FRESH").length;
  const checked = portfolios?.filter(canCheck);
  const exceptions = checked?.reduce((sum, p) => sum + p.valuation.outOfBandCount, 0);
  return (
    <section className="metrics" aria-label="전체 자산 요약">
      <div className="metric balance">
        <Link to="/assets">전체 자산 (KRW) <span aria-hidden="true">↗</span></Link>
        <strong>{summary.totalValueKrw === null ? "계산 불가" : formatKrw(summary.totalValueKrw)}</strong>
        <span>{summary.totalValueKrw === null
          ? `확인된 금액 ${formatKrw(summary.knownValueKrw)} · 미확인 ${summary.unknownAssetSlotIds.length}개`
          : `계좌 ${count ?? "–"}개 · ${CALCULATION_LABEL[summary.calculationStatus]}`}</span>
      </div>
      <div className="metric">
        배정 자산
        <strong>{assigned} <small>/ {items.length}개</small></strong>
        <span>미배정 {items.length - assigned - partial}개{partial > 0 && ` · 일부 배정 ${partial}개`}</span>
        {items.length > 0 && <progress aria-label="자산 배정" value={assigned} max={items.length} />}
      </div>
      <div className="metric">
        허용 초과 항목
        <strong>{checked?.length ? `${exceptions}개` : "–"}</strong>
        <span>평가 가능 {checked?.length ?? "–"} / {portfolios?.length ?? "–"}개 포트폴리오</span>
      </div>
      <div className="metric">
        시세 최신성
        <strong>{securities.length ? FRESHNESS_LABEL[summary.freshness] : "–"}</strong>
        <span>최신 {fresh} / {securities.length}개 보유 항목</span>
        {securities.length > 0 && <progress aria-label="최신 시세" value={fresh} max={securities.length} />}
      </div>
    </section>
  );
}

function PortfolioCard({ portfolio: p }: { portfolio: Portfolio }) {
  const v = p.valuation;
  const url = `/portfolios/${p.portfolioId}`;
  return (
    <article className="card portfolio-card">
      <div className="section-heading">
        <h3>{p.name} <KindBadge kind={p.kind} /></h3>
        {!p.currentPlan ? <span className="badge">계획 전</span>
          : !canCheck(p) ? <span className="badge warning">{v.recalculationPending ? "평가 중" : "확인 필요"}</span>
          : v.outOfBandCount ? <span className="badge warning">이탈 {v.outOfBandCount}개</span>
          : <span className="badge good">범위 안</span>}
      </div>
      <strong>{v.totalValueKrw === null ? CALCULATION_LABEL[v.calculationStatus] : formatKrw(v.totalValueKrw)}</strong>
      <div className="section-heading">
        <span className="muted">{p.currentPlan ? `계획 v${p.currentPlan.versionNumber} · 시세 ${FRESHNESS_LABEL[v.freshness]}` : "발행된 계획 없음"}</span>
        <Link to={p.currentPlan ? url : url + "/plan"}>{p.currentPlan ? "열기" : "계획 작성"}</Link>
      </div>
    </article>
  );
}

function DriftSummary({ portfolios }: { portfolios: Portfolio[] }) {
  const flagged = portfolios.filter((p) => canCheck(p) && p.valuation.outOfBandCount > 0);
  return (
    <section>
      <h2>이탈 요약</h2>
      {flagged.length === 0 ? (
        <p className="empty">{portfolios.some(canCheck) ? "평가 가능한 포트폴리오에 허용 범위를 벗어난 항목이 없습니다." : "현재 이탈을 확인할 수 있는 포트폴리오가 없습니다."}</p>
      ) : (
        <div className="table-scroll">
          <table className="drift-summary" aria-label="이탈 요약">
            <thead>
              <tr>
                <th>포트폴리오</th><th>항목</th><th className="num">목표 %</th>
                <th className="num">현재 %</th><th className="num">이탈 %p</th><th>상태</th>
              </tr>
            </thead>
            {flagged.map((p) => <DriftRows key={p.portfolioId} portfolio={p} />)}
          </table>
        </div>
      )}
    </section>
  );
}

function DriftRows({ portfolio }: { portfolio: Portfolio }) {
  const detail = usePortfolio(portfolio.portfolioId);
  const items = detail.data?.items.filter((item) => item.driftState === "OUT_OF_BAND");
  const link = <Link to={`/portfolios/${portfolio.portfolioId}`}>{portfolio.name}</Link>;
  return (
    <tbody>
      {items?.map((item) => (
        <tr key={item.key} className="drift-row">
          <td>{link}</td><td>{itemLabel(item)}</td>
          <td className="num"><span className="mobile-label">목표 </span>{formatPct(item.targetWeightPct)}<span className="mobile-label">%</span></td>
          <td className="num"><span className="mobile-label">현재 </span>{formatPct(item.currentWeightPct)}<span className="mobile-label">%</span></td>
          <td className="num"><Drift value={item.driftPp} /></td>
          <td><span className="badge warning">허용 초과</span></td>
        </tr>
      ))}
      {!items?.length && (
        <tr>
          <td>{link}</td>
          <td colSpan={5}>{detail.isError ? <Retry error={detail.error} retry={detail.refetch} />
            : detail.isPending ? "불러오는 중…" : "현재 허용 초과 항목이 없습니다."}</td>
        </tr>
      )}
    </tbody>
  );
}
