import { useMutation, useQuery } from "@tanstack/react-query";
import { useEffect, useRef } from "react";
import { type Instrument, type TransactionInput, previewTransaction, recordTransaction } from "../../api/ledger";
import { ApiError } from "../../api/client";
import { allocateSlots, changeAllocation, listAllocations } from "../../api/portfolios";
import { formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { FxNote } from "../transactions/FxNote";
import { TransactionForm, today } from "../transactions/TransactionForm";

export type PickedInstrument = Pick<Instrument, "id" | "name" | "currency"> & { symbol: string | null };

/** 포트폴리오에 담을 자산 하나: 계좌 + 종목 또는 통화. */
export interface ShareTarget {
  accountId: string;
  accountName: string;
  /** 현금이면 null. */
  instrument: PickedInstrument | null;
  currency: string;
  /** 그 계좌에 아직 없는 자산이면 null. */
  assetSlotId: string | null;
}

/** 정한 수량만큼 담기에 모자란 만큼. 수량은 서버가 계산한 값이다. */
export interface Shortage {
  target: ShareTarget;
  shortfall: string;
  portfolioQuantity: string;
}

export function shortageFrom(error: unknown, target: ShareTarget, quantity: string): Shortage | null {
  if (error instanceof ApiError && error.code === "ALLOCATION_EXCEEDED" && error.details.shortfall) {
    return { target, shortfall: error.details.shortfall, portfolioQuantity: quantity };
  }
  return null;
}

/** 이 포트폴리오의 몫을 그 수량으로 맞춘다. 보유가 모자라면 저장하지 않고 모자란 만큼을 돌려준다. */
export async function setShare(portfolioId: string, target: ShareTarget, quantity: string): Promise<Shortage | null> {
  const everything = { target, shortfall: quantity, portfolioQuantity: quantity };
  if (target.assetSlotId === null) {
    return everything;
  }
  const current = (await listAllocations(portfolioId, true)).find((row) => row.assetSlotId === target.assetSlotId);
  try {
    if (current) {
      await changeAllocation(current, { quantity });
    } else {
      await allocateSlots(portfolioId, [{ assetSlotId: target.assetSlotId, quantity }]);
    }
    return null;
  } catch (error) {
    // 다른 포트폴리오에 전량 배정돼 있으면 남는 수량이 없다. 새로 사는 것으로 이어지고, 거기서 다시 동의를 받는다.
    if (!current && error instanceof ApiError && error.code === "ALLOCATION_CONFLICT") {
      return everything;
    }
    const shortage = shortageFrom(error, target, quantity);
    if (shortage === null) {
      throw error;
    }
    return shortage;
  }
}

/** 모자란 만큼 매수(종목)나 입금(현금)으로 기록할지 묻는다. 동의해야만 자산과 포트폴리오가 바뀐다. */
export function ShortageDialog({ shortage, portfolio, onSaved, onClose }: {
  shortage: Shortage; portfolio: { id: string; name: string }; onSaved: () => unknown; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);
  const { target, shortfall, portfolioQuantity } = shortage;
  return (
    <dialog ref={dialog} className="account-import" aria-labelledby="shortage-title" onCancel={onClose}>
      <h2 id="shortage-title">{target.instrument ? "자산에 추가하시겠습니까? (매수)" : "입금하시겠습니까?"}</h2>
      {target.instrument ? (
        <>
          <p>
            {target.instrument.name} <strong>{formatDecimal(shortfall)}주</strong>가 부족합니다. 동의하면 {target.accountName}에 현재가 매수로 기록하고{" "}
            {portfolio.name}의 몫을 {formatDecimal(portfolioQuantity)}주로 맞춥니다.
          </p>
          <p className="hint">기록만 합니다. 실제 주문은 나가지 않습니다.</p>
          <TransactionForm
            accountId={target.accountId}
            purchase={{ instrument: target.instrument, quantity: shortfall, portfolioId: portfolio.id, portfolioQuantity }}
            onSaved={onSaved}
            onCancel={onClose}
          />
        </>
      ) : (
        <DepositStep shortage={shortage} portfolio={portfolio} onSaved={onSaved} onClose={onClose} />
      )}
    </dialog>
  );
}

function DepositStep({ shortage, portfolio, onSaved, onClose }: {
  shortage: Shortage; portfolio: { id: string; name: string }; onSaved: () => unknown; onClose: () => void }) {
  const { target, shortfall, portfolioQuantity } = shortage;
  const body: TransactionInput = {
    accountId: target.accountId, entryType: "CASH_IN", tradeDate: today(), currency: target.currency, cashAmount: shortfall,
  };
  const preview = useQuery({
    queryKey: ["transaction-estimate", JSON.stringify(body)], queryFn: () => previewTransaction(body), gcTime: 0, retry: false,
  });
  const save = useMutation({
    mutationFn: (fixWholeAllocation: boolean) =>
      recordTransaction({ ...body, portfolioId: portfolio.id, portfolioQuantity, ...(fixWholeAllocation && { fixWholeAllocation }) }),
    onSuccess: () => void onSaved(),
  });
  const needsConsent = save.error instanceof ApiError && save.error.code === "ALLOCATION_CONFLICT";
  return (
    <>
      <p>
        {target.accountName}의 현금이 <strong>{formatDecimal(shortfall)} {target.currency}</strong> 부족합니다. 동의하면 오늘 날짜의 입금으로
        기록하고 {portfolio.name}의 몫을 {formatDecimal(portfolioQuantity)} {target.currency}로 맞춥니다.
      </p>
      {preview.data && <FxNote preview={preview.data} currency={target.currency} />}
      <p className="hint">기록만 합니다. 실제 이체는 일어나지 않습니다.</p>
      {save.isError && <p className="form-error" role="alert">{errorMessage(save.error)}</p>}
      <div className="actions">
        <button type="button" className="secondary" onClick={onClose}>취소</button>
        <button type="button" disabled={save.isPending} onClick={() => save.mutate(needsConsent)}>
          {needsConsent ? "그 배정을 고정하고 입금" : "동의하고 입금"}
        </button>
      </div>
    </>
  );
}
