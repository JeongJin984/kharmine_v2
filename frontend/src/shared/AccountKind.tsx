import { useEffect, useRef } from "react";
import { ApiError } from "../api/client";
import type { AccountKind, PortfolioKind } from "../api/ledger";

const LABEL: Record<PortfolioKind, string> = { REAL: "실물", VIRTUAL: "가상", MIXED: "실물·가상 섞임" };

/** 실물(증권사에서 불러옴)과 가상(직접 만듦) 라벨 (ADR 0027). 아직 자산이 없는 포트폴리오는 정해지지 않아 라벨이 없다. */
export function KindBadge({ kind }: { kind: PortfolioKind | null | undefined }) {
  return kind ? <span className={`badge kind-${kind.toLowerCase()}`}>{LABEL[kind]}</span> : null;
}

/** 선택 목록에는 라벨을 넣을 수 없어 글자로 붙인다. */
export function withKind(name: string, kind: PortfolioKind | null | undefined): string {
  return kind ? `${name} (${LABEL[kind]})` : name;
}

/** 이 구분의 포트폴리오에 담을 수 있는 계좌만. 정해지지 않았으면 모두. 섞인 포트폴리오는 서버가 막고 이유를 알려 준다. */
export function accountsFor<T extends { kind?: AccountKind }>(accounts: T[], kind: PortfolioKind | null | undefined): T[] {
  return kind === "REAL" || kind === "VIRTUAL" ? accounts.filter((account) => account.kind === kind) : accounts;
}

export function isKindMismatch(error: unknown): error is ApiError {
  return error instanceof ApiError && error.code === "ACCOUNT_KIND_MISMATCH";
}

/** 실물과 가상을 섞으려 해서 막혔다고 알리는 창. 다른 오류에는 아무것도 띄우지 않는다. */
export function KindMismatchAlert({ error, onClose }: { error: unknown; onClose: () => void }) {
  return isKindMismatch(error) ? <Alert message={error.message} onClose={onClose} /> : null;
}

function Alert({ message, onClose }: { message: string; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);
  return (
    <dialog ref={dialog} role="alertdialog" className="account-import kind-alert" aria-labelledby="kind-alert-title" onCancel={onClose}>
      <h2 id="kind-alert-title">실물과 가상은 함께 담을 수 없습니다</h2>
      <p>{message}</p>
      <div className="actions">
        <button type="button" autoFocus onClick={onClose}>확인</button>
      </div>
    </dialog>
  );
}
