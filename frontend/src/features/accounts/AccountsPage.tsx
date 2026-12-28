import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link } from "react-router";
import { type Account, createAccount, listAccounts, updateAccount } from "../../api/ledger";
import { errorMessage } from "../auth/formHelpers";
import { AccountImportButton } from "./AccountImport";

const ACCOUNTS_KEY = ["accounts"] as const;

/** S03 계좌 목록: 기록용 계좌 만들기, 보관·보관 해제. 실제 증권계좌와 연결되지 않는다. */
export function AccountsPage() {
  const queryClient = useQueryClient();
  const [tab, setTab] = useState<"ACTIVE" | "ARCHIVED">("ACTIVE");
  const accounts = useQuery({ queryKey: [...ACCOUNTS_KEY, tab], queryFn: () => listAccounts(tab) });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ACCOUNTS_KEY });

  const changeStatus = useMutation({
    mutationFn: (account: Account) =>
      updateAccount(account, { status: account.status === "ACTIVE" ? "ARCHIVED" : "ACTIVE" }),
    onSuccess: refresh,
  });

  return (
    <main>
      <h1>계좌</h1>
      <p className="muted">
        여기의 계좌는 기록을 묶는 용도이며 실제 증권계좌와 자동으로 연동되지 않습니다. 계좌번호는 입력하지 마세요.
      </p>
      <div className="actions">
        <AccountImportButton />
        <span className="hint">증권사 계좌의 보유를 한 번 읽어 와 새 계좌와 포트폴리오로 저장합니다. 자동으로 갱신되지는 않습니다.</span>
      </div>
      <CreateAccountForm onCreated={refresh} />

      <div role="tablist" aria-label="계좌 상태" className="tabs">
        <button type="button" role="tab" aria-selected={tab === "ACTIVE"} onClick={() => setTab("ACTIVE")}>
          사용 중
        </button>
        <button type="button" role="tab" aria-selected={tab === "ARCHIVED"} onClick={() => setTab("ARCHIVED")}>
          보관됨
        </button>
      </div>

      {accounts.isPending && <p role="status">불러오는 중…</p>}
      {accounts.isError && (
        <p className="form-error" role="alert">
          {errorMessage(accounts.error)}{" "}
          <button type="button" className="link" onClick={() => void accounts.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {changeStatus.isError && (
        <p className="form-error" role="alert">
          {errorMessage(changeStatus.error)}
        </p>
      )}
      {accounts.data && accounts.data.length === 0 && (
        <p className="empty">
          {tab === "ACTIVE" ? "아직 계좌가 없습니다. 위에서 첫 계좌를 만들어 보세요." : "보관된 계좌가 없습니다."}
        </p>
      )}
      {accounts.data && accounts.data.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">이름</th>
                <th scope="col">기관명</th>
                <th scope="col">메모</th>
                <th scope="col">매수·매도 현금 반영</th>
                <th scope="col">
                  <span className="visually-hidden">동작</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {accounts.data.map((account) => (
                <tr key={account.id}>
                  <td>
                    <Link to={`/accounts/${account.id}`}>{account.name}</Link>
                  </td>
                  <td>{account.institutionLabel ?? "–"}</td>
                  <td className="memo">{account.memo ?? "–"}</td>
                  <td>{account.tradeAffectsCashDefault ? "켜짐" : "꺼짐"}</td>
                  <td>
                    <button
                      type="button"
                      className="secondary"
                      disabled={changeStatus.isPending}
                      onClick={() => changeStatus.mutate(account)}
                    >
                      {account.status === "ACTIVE" ? "보관" : "보관 해제"}
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {tab === "ARCHIVED" && (
        <p className="muted">
          보관을 해제하면 거래와 보유가 그대로 돌아옵니다. 보관할 때 끝난 포트폴리오 배정은 자동으로 되살아나지 않습니다.
        </p>
      )}
    </main>
  );
}

function CreateAccountForm({ onCreated }: { onCreated: () => unknown }) {
  const [name, setName] = useState("");
  const [institutionLabel, setInstitutionLabel] = useState("");
  const [memo, setMemo] = useState("");
  const [tradeAffectsCash, setTradeAffectsCash] = useState(true);

  const create = useMutation({
    mutationFn: () =>
      createAccount({
        name,
        institutionLabel: institutionLabel || undefined,
        memo: memo || undefined,
        tradeAffectsCashDefault: tradeAffectsCash,
      }),
    onSuccess: () => {
      setName("");
      setInstitutionLabel("");
      setMemo("");
      void onCreated();
    },
  });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  return (
    <form onSubmit={onSubmit} noValidate className="card create-account" aria-label="계좌 만들기">
      <h2>계좌 만들기</h2>
      <div>
        <label htmlFor="account-name">이름 (1~40자)</label>
        <input id="account-name" value={name} maxLength={40} required onChange={(event) => setName(event.target.value)} />
      </div>
      <div>
        <label htmlFor="account-institution">기관명 (선택)</label>
        <input
          id="account-institution"
          value={institutionLabel}
          maxLength={60}
          onChange={(event) => setInstitutionLabel(event.target.value)}
        />
      </div>
      <div>
        <label htmlFor="account-memo">메모 (선택, 계좌번호는 적지 마세요)</label>
        <input id="account-memo" value={memo} maxLength={200} onChange={(event) => setMemo(event.target.value)} />
      </div>
      <label className="inline">
        <input type="checkbox" checked={tradeAffectsCash} onChange={(event) => setTradeAffectsCash(event.target.checked)} />{" "}
        매수·매도를 현금에 반영 (기본값)
      </label>
      {create.isError && (
        <p className="form-error" role="alert">
          {errorMessage(create.error)}
        </p>
      )}
      <button type="submit" disabled={create.isPending || name.trim() === ""}>
        {create.isPending ? "만드는 중…" : "계좌 만들기"}
      </button>
    </form>
  );
}
