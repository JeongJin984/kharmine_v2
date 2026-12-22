import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { fetchAssets, listAccounts } from "../api/ledger";
import { SummaryLine } from "../features/assets/AssetTable";
import { errorMessage } from "../features/auth/formHelpers";
import { useMe } from "../features/auth/useMe";
import { MarketBar, PRICED_DATA_KEY } from "../shared/MarketBar";

/** S02 대시보드: 전체 자산 요약, 시세 최신성, 계좌 바로가기. 포트폴리오 카드·이탈 요약은 포트폴리오 기능과 함께 들어온다. */
export function HomePage() {
  const me = useMe();
  const assets = useQuery({ queryKey: [...PRICED_DATA_KEY, "assets", "dashboard"], queryFn: () => fetchAssets() });
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });

  return (
    <main>
      <h1>{me.data ? `${me.data.nickname} 님, 환영합니다` : "환영합니다"}</h1>
      <MarketBar scope="DASHBOARD" />

      <h2>전체 자산</h2>
      {assets.isPending && <p role="status">불러오는 중…</p>}
      {assets.isError && (
        <p className="form-error" role="alert">
          {errorMessage(assets.error)}{" "}
          <button type="button" className="link" onClick={() => void assets.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {assets.data && (
        <>
          <SummaryLine label="합계" summary={assets.data.unfilteredSummary} />
          <p className="muted">본인이 입력한 보유 기준이며, 투자 수익률이 아닙니다.</p>
          <p>
            <Link to="/assets">자산 자세히 보기</Link>
          </p>
        </>
      )}

      <h2>계좌</h2>
      {accounts.isPending && <p role="status">불러오는 중…</p>}
      {accounts.isError && (
        <p className="form-error" role="alert">
          {errorMessage(accounts.error)}
        </p>
      )}
      {accounts.data && accounts.data.length === 0 && (
        <p className="empty">
          아직 계좌가 없습니다. <Link to="/accounts">계좌를 만들고</Link> 보유와 거래를 입력해 보세요.
        </p>
      )}
      {accounts.data && accounts.data.length > 0 && (
        <ul>
          {accounts.data.map((account) => (
            <li key={account.id}>
              <Link to={`/accounts/${account.id}`}>{account.name}</Link>
              {account.institutionLabel && <span className="muted"> · {account.institutionLabel}</span>}
            </li>
          ))}
        </ul>
      )}
    </main>
  );
}
