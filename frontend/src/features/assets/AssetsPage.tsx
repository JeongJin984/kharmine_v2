import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { fetchAssets, listAccounts } from "../../api/ledger";
import { MarketBar, PRICED_DATA_KEY } from "../../shared/MarketBar";
import { formatDecimal, formatKrw } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { AssetTable, SummaryLine, assetName } from "./AssetTable";

/** S04 자산: 계좌별 / 종목별 보기, 계좌 필터. 필터를 걸어도 전체 합계는 그대로 보여 준다(AT-13). */
export function AssetsPage() {
  const [view, setView] = useState<"ACCOUNT" | "INSTRUMENT">("ACCOUNT");
  const [accountId, setAccountId] = useState("");
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });
  const assets = useQuery({
    queryKey: [...PRICED_DATA_KEY, "assets", view, accountId],
    queryFn: () => fetchAssets({ view, accountId: accountId || undefined }),
  });

  return (
    <main>
      <h1>자산</h1>
      <MarketBar scope="ASSETS" />
      <p className="muted">보유 수량과 현금은 본인이 입력한 거래 기준입니다.</p>
      <div className="toolbar">
        <fieldset>
          <legend>보기</legend>
          <label className="inline">
            <input type="radio" name="view" checked={view === "ACCOUNT"} onChange={() => setView("ACCOUNT")} /> 계좌별
          </label>
          <label className="inline">
            <input type="radio" name="view" checked={view === "INSTRUMENT"} onChange={() => setView("INSTRUMENT")} />{" "}
            종목별
          </label>
        </fieldset>
        <label htmlFor="asset-account-filter">계좌</label>
        <select id="asset-account-filter" value={accountId} onChange={(event) => setAccountId(event.target.value)}>
          <option value="">전체 계좌</option>
          {accounts.data?.map((account) => (
            <option key={account.id} value={account.id}>
              {account.name}
            </option>
          ))}
        </select>
      </div>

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
          <SummaryLine label="전체 합계" summary={assets.data.unfilteredSummary} />
          {accountId !== "" && (
            <>
              <SummaryLine label="선택한 계좌 소계" summary={assets.data.filteredSubtotal} />
              <p className="muted">일부 자산만 표시 중입니다. 전체 합계는 필터와 무관합니다.</p>
            </>
          )}
          {view === "ACCOUNT" ? (
            <AssetTable items={assets.data.items} showAccount />
          ) : assets.data.instruments.length === 0 ? (
            <p className="empty">보유 자산이 없습니다.</p>
          ) : (
            assets.data.instruments.map((group) => (
              <details key={`${group.kind}:${group.instrumentId ?? group.currency}`} className="group">
                <summary>
                  {assetName(group)} · 수량 {formatDecimal(group.quantity)} · 평가금액{" "}
                  {group.valuation.totalValueKrw !== null ? formatKrw(group.valuation.totalValueKrw) : "계산 불가"} ·
                  계좌 {group.accounts.length}개
                </summary>
                <AssetTable items={group.accounts} showAccount />
              </details>
            ))
          )}
        </>
      )}
    </main>
  );
}
