import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useParams } from "react-router";
import { fetchAssets, listAccounts } from "../../api/ledger";
import { KindBadge } from "../../shared/AccountKind";
import { MarketBar, PRICED_DATA_KEY } from "../../shared/MarketBar";
import { AssetTable, SummaryLine } from "../assets/AssetTable";
import { errorMessage } from "../auth/formHelpers";
import { AccountSettings } from "./AccountSettings";
import { TransactionForm } from "../transactions/TransactionForm";
import { TRANSACTIONS_KEY, TransactionList } from "../transactions/TransactionList";

/** S14 계좌 상세: 시세 바, 보유·현금, 거래 입력, 이 계좌의 거래 내역. */
export function AccountDetailPage() {
  const { accountId = "" } = useParams();
  const queryClient = useQueryClient();
  const accounts = useQuery({ queryKey: ["accounts", "all"], queryFn: () => listAccounts() });
  const account = accounts.data?.find((candidate) => candidate.id === accountId);
  const assets = useQuery({
    queryKey: [...PRICED_DATA_KEY, "assets", "account", accountId],
    queryFn: () => fetchAssets({ accountId }),
    enabled: account?.status === "ACTIVE",
  });

  function afterSave() {
    void queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
    void queryClient.invalidateQueries({ queryKey: TRANSACTIONS_KEY });
  }

  if (accounts.isPending) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (accounts.isError) {
    return (
      <main>
        <p className="form-error" role="alert">
          {errorMessage(accounts.error)}
        </p>
      </main>
    );
  }
  if (!account) {
    return (
      <main>
        <h1>계좌를 찾을 수 없습니다</h1>
        <p>
          <Link to="/accounts">계좌 목록으로</Link>
        </p>
      </main>
    );
  }

  return (
    <main>
      <p>
        <Link to="/accounts">← 계좌 목록</Link>
      </p>
      <div className="title-with-action">
        <h1>{account.name}</h1>
        <KindBadge kind={account.kind} />
      </div>
      {account.institutionLabel && <p className="muted">{account.institutionLabel}</p>}

      {account.status === "ARCHIVED" ? (
        <p className="form-info" role="note">
          보관된 계좌입니다. 거래를 입력하려면 계좌 목록에서 보관을 해제하세요. 거래 이력은 아래에서 볼 수 있습니다.
        </p>
      ) : (
        <>
          <MarketBar scope="ACCOUNT" targetId={account.id} />
          <h2>보유</h2>
          <p className="muted">보유 수량과 현금은 본인이 입력한 거래 기준입니다.</p>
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
              <SummaryLine label="이 계좌 합계" summary={assets.data.filteredSubtotal} />
              {/* 다 판 종목과 0원 현금은 숨긴다. 음수 현금은 남긴다. */}
              <AssetTable items={assets.data.items.filter((item) => /[1-9]/.test(item.quantity))} showAccount={false} />
            </>
          )}
          <TransactionForm accountId={account.id} onSaved={afterSave} />
        </>
      )}

      <h2>거래 내역</h2>
      <TransactionList filter={{ accountId: account.id }} readOnly={account.status === "ARCHIVED"} />

      <AccountSettings key={account.version} account={account} />
    </main>
  );
}
