import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { type Transaction, type TransactionFilter, deleteTransaction, fetchRevisions, fetchTransactions } from "../../api/ledger";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { ENTRY_TYPE_LABEL, formatDateTime, formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { TransactionForm } from "./TransactionForm";

export const TRANSACTIONS_KEY = ["transactions"] as const;

/** 거래 한 줄의 내용 요약. 서버가 준 값을 그대로 보여 준다. */
function describe(transaction: Transaction): string {
  const parts: string[] = [];
  if (transaction.instrumentName !== null) {
    parts.push(`${transaction.instrumentName} (${transaction.symbol})`);
  }
  if (transaction.quantity !== null) {
    parts.push(`수량 ${formatDecimal(transaction.quantity)}`);
  }
  if (transaction.unitPrice !== null) {
    parts.push(`단가 ${formatDecimal(transaction.unitPrice)}`);
  }
  if (transaction.cashAmount !== null) {
    parts.push(`금액 ${formatDecimal(transaction.cashAmount)}`);
  }
  if (transaction.adjustmentTarget !== null) {
    parts.push(`맞춘 값 ${formatDecimal(transaction.adjustmentTarget)}`);
  }
  parts.push(transaction.currency);
  if ((transaction.entryType === "BUY" || transaction.entryType === "SELL") && !transaction.affectsCash) {
    parts.push("현금 미반영");
  }
  return parts.join(" · ");
}

/**
 * 거래 목록(최신 리비전). 20건씩 더 불러온다. 정정은 목록 아래 폼에서, 삭제는 확인 후 진행하고, 이력은 "이력"에서 본다.
 * 삭제해도 이력은 남는다(새 리비전).
 */
export function TransactionList({ filter = {}, readOnly = false }: { filter?: TransactionFilter; readOnly?: boolean }) {
  const queryClient = useQueryClient();
  const [historyOf, setHistoryOf] = useState<string | null>(null);
  const [editing, setEditing] = useState<Transaction | null>(null);
  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: TRANSACTIONS_KEY });
    void queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
  };
  const list = useInfiniteQuery({
    queryKey: [...TRANSACTIONS_KEY, "list", filter],
    queryFn: ({ pageParam }) => fetchTransactions({ ...filter, cursor: pageParam }),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor,
  });
  const remove = useMutation({
    mutationFn: deleteTransaction,
    onSuccess: refresh,
  });

  const transactions = list.data?.pages.flatMap((page) => page.items) ?? [];

  function confirmDelete(transaction: Transaction) {
    const label = `${transaction.tradeDate} ${ENTRY_TYPE_LABEL[transaction.entryType]}`;
    if (window.confirm(`${label} 거래를 삭제할까요? 보유 합계에서 빠지고, 이력에는 남습니다.`)) {
      remove.mutate(transaction);
    }
  }

  return (
    <section aria-label="거래 내역">
      {list.isPending && <p role="status">불러오는 중…</p>}
      {list.isError && (
        <p className="form-error" role="alert">
          {errorMessage(list.error)}{" "}
          <button type="button" className="link" onClick={() => void list.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {remove.isError && (
        <p className="form-error" role="alert">
          {errorMessage(remove.error)}
        </p>
      )}
      {list.data && transactions.length === 0 && <p className="empty">거래가 없습니다.</p>}
      {transactions.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">날짜</th>
                <th scope="col">유형</th>
                <th scope="col">내용</th>
                <th scope="col">메모</th>
                <th scope="col">
                  <span className="visually-hidden">동작</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {transactions.map((transaction) => (
                <tr key={transaction.entryId}>
                  <td>{transaction.tradeDate}</td>
                  <td>
                    {ENTRY_TYPE_LABEL[transaction.entryType]}
                    {transaction.revisionNo > 1 && <span className="muted"> (정정됨)</span>}
                  </td>
                  <td>{describe(transaction)}</td>
                  <td>{transaction.note ?? "–"}</td>
                  <td>
                    <button
                      type="button"
                      className="link"
                      onClick={() => setHistoryOf(historyOf === transaction.entryId ? null : transaction.entryId)}
                    >
                      이력
                    </button>
                    {!readOnly && (
                      <>
                        {" "}
                        <button type="button" className="link" onClick={() => setEditing(transaction)}>
                          정정
                        </button>{" "}
                        <button type="button" className="link" disabled={remove.isPending} onClick={() => confirmDelete(transaction)}>
                          삭제
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {editing !== null && (
        <TransactionForm
          key={`${editing.entryId}:${editing.version}`}
          accountId={editing.accountId}
          editing={editing}
          onCancel={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            refresh();
          }}
        />
      )}
      {historyOf !== null && <RevisionHistory entryId={historyOf} />}
      {list.hasNextPage && (
        <button type="button" className="secondary" disabled={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>
          {list.isFetchingNextPage ? "불러오는 중…" : "더 보기"}
        </button>
      )}
    </section>
  );
}

function RevisionHistory({ entryId }: { entryId: string }) {
  const revisions = useQuery({ queryKey: [...TRANSACTIONS_KEY, "revisions", entryId], queryFn: () => fetchRevisions(entryId) });
  return (
    <aside className="card" aria-label="거래 이력">
      <h3>이력</h3>
      {revisions.isPending && <p role="status">불러오는 중…</p>}
      {revisions.isError && (
        <p className="form-error" role="alert">
          {errorMessage(revisions.error)}
        </p>
      )}
      {revisions.data && (
        <ol>
          {revisions.data.map((revision) => (
            <li key={revision.revisionNo}>
              {formatDateTime(revision.revisedAt)} · {revision.deleted ? "삭제" : revision.revisionNo === 1 ? "입력" : "정정"} ·{" "}
              {ENTRY_TYPE_LABEL[revision.entryType]} · {describe(revision)}
            </li>
          ))}
        </ol>
      )}
    </aside>
  );
}
