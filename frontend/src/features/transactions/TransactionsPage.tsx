import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { type EntryType, type TransactionFilter, listAccounts } from "../../api/ledger";
import { ENTRY_TYPE_LABEL } from "../../shared/format";
import { TransactionList } from "./TransactionList";

const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** 서버의 to는 그날을 포함하지 않는다. 화면의 종료일은 그날까지이므로 하루 뒤로 바꿔 보낸다. */
function dayAfter(date: string): string {
  const next = new Date(`${date}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + 1);
  return next.toISOString().slice(0, 10);
}

/** S05 거래내역: 전체 계좌의 거래와 필터. 입력은 각 계좌 화면에서 한다. 주소의 from·to(날짜)로 기간을 미리 정할 수 있다. */
export function TransactionsPage() {
  const [params] = useSearchParams();
  const initial = (name: string) => {
    const value = params.get(name) ?? "";
    return DATE.test(value) ? value : undefined;
  };
  const [filter, setFilter] = useState<TransactionFilter>({ from: initial("from"), to: initial("to") });
  const accounts = useQuery({ queryKey: ["accounts", "all"], queryFn: () => listAccounts() });
  const change = (next: TransactionFilter) => setFilter((current) => ({ ...current, ...next }));
  return (
    <main>
      <h1>거래내역</h1>
      <p className="muted">
        거래를 입력하려면 <Link to="/accounts">계좌</Link>를 열어 주세요. 삭제한 거래도 이력에는 남습니다.
      </p>
      <div className="toolbar filters">
        <div>
          <label htmlFor="tx-filter-account">계좌</label>
          <select id="tx-filter-account" value={filter.accountId ?? ""} onChange={(event) => change({ accountId: event.target.value || undefined })}>
            <option value="">전체 계좌</option>
            {accounts.data?.map((account) => (
              <option key={account.id} value={account.id}>
                {account.name}
              </option>
            ))}
          </select>
        </div>
        <div>
          <label htmlFor="tx-filter-type">거래 유형</label>
          <select
            id="tx-filter-type"
            value={filter.entryType ?? ""}
            onChange={(event) => change({ entryType: (event.target.value || undefined) as EntryType | undefined })}
          >
            <option value="">전체 유형</option>
            {Object.entries(ENTRY_TYPE_LABEL).map(([type, label]) => (
              <option key={type} value={type}>
                {label}
              </option>
            ))}
          </select>
        </div>
        <div>
          <label htmlFor="tx-filter-from">시작일</label>
          <input id="tx-filter-from" type="date" value={filter.from ?? ""} onChange={(event) => change({ from: event.target.value || undefined })} />
        </div>
        <div>
          <label htmlFor="tx-filter-to">종료일</label>
          <input id="tx-filter-to" type="date" value={filter.to ?? ""} onChange={(event) => change({ to: event.target.value || undefined })} />
        </div>
      </div>
      <TransactionList filter={{ ...filter, to: filter.to ? dayAfter(filter.to) : undefined }} />
    </main>
  );
}
