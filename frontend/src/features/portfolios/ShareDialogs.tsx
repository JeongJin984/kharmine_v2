import { useMutation, useQuery } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { type AssetItem, type TransactionInput, listAccounts, recordTransaction } from "../../api/ledger";
import { type Allocation, type SharePreview, changeAllocation, endAllocation, listAllocations, previewShare } from "../../api/portfolios";
import { accountsFor, withKind } from "../../shared/AccountKind";
import { Modal } from "../../shared/Modal";
import { formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { isZero } from "../transactions/AllocationReductions";
import { TransactionForm, today } from "../transactions/TransactionForm";
import { type ShareTarget, type Shortage, type ShortagePortfolio, setShare } from "./ShortageDialog";

/** 포트폴리오에 담긴 자산 하나(종목 또는 통화)와 그 자산을 가진 계좌들. */
export interface ShareGroup {
  key: string;
  label: string;
  /** 이 포트폴리오에 담긴 슬롯. */
  slots: AssetItem[];
}

export function shareTarget(asset: AssetItem): ShareTarget {
  return {
    accountId: asset.accountId,
    accountName: asset.accountName,
    accountKind: asset.accountKind,
    instrument: asset.instrumentId === null
      ? null
      : { id: asset.instrumentId, name: asset.instrumentName ?? "종목", symbol: asset.symbol, currency: asset.currency },
    currency: asset.currency,
    assetSlotId: asset.assetSlotId,
  };
}

function plain(value: string): string {
  return formatDecimal(value).replaceAll(",", "");
}

/** 0 이상의 수만. 빼기 기호나 글자가 있으면 저장할 수 없다. 자릿수와 소수 허용은 서버가 확인한다. */
function isQuantity(value: string): boolean {
  return /^\d+(\.\d+)?$/.test(value);
}

interface Reduction { target: ShareTarget; quantity: string; preview: SharePreview }

/**
 * 수량 변경 (S08, ADR 0028): 계좌를 먼저 고르고 그 계좌에서 담을 수량을 정한다.
 * 미배정이 있으면 사지 않고 담고, 모자라면 매수(입금) 창으로, 줄이면 매도(출금) 확인으로 이어진다.
 */
export function ShareDialog({ group, held, allocations, portfolio, onSaved, onShortage, onClose }: {
  group: ShareGroup;
  /** 이 자산을 가진 모든 슬롯. 이 포트폴리오에 담지 않은 계좌도 있다. */
  held: AssetItem[];
  allocations: Map<string, Allocation>;
  portfolio: ShortagePortfolio;
  onSaved: () => unknown;
  onShortage: (shortage: Shortage) => void;
  onClose: () => void;
}) {
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });
  const [accountId, setAccountId] = useState(group.slots.length === 1 ? (group.slots[0]?.accountId ?? "") : "");
  const [typed, setTyped] = useState<string | null>(null);
  const [reduction, setReduction] = useState<Reduction | null>(null);

  const sample = group.slots[0] as AssetItem;
  const unit = sample.kind === "CASH" ? sample.currency : "주";
  const slotOf = (id: string) => held.find((item) => item.accountId === id);
  // 담긴 계좌, 가진 계좌, 나머지 순서로 보여 준다.
  const rank = (id: string) => (group.slots.some((item) => item.accountId === id) ? 0 : slotOf(id) ? 1 : 2);
  const choices = accountsFor(accounts.data ?? [], portfolio.kind).toSorted((a, b) => rank(a.id) - rank(b.id));
  const account = choices.find((candidate) => candidate.id === accountId);
  const slot = slotOf(accountId);
  const allocation = slot && allocations.get(slot.assetSlotId);

  // 지금 몫과 미배정 수량. 수량을 0으로 물어보면 지금 상태만 알 수 있다.
  const now = useQuery({
    queryKey: ["share-preview", portfolio.id, slot?.assetSlotId, allocation?.version],
    queryFn: () => previewShare(portfolio.id, slot?.assetSlotId ?? "", "0"),
    enabled: slot !== undefined,
    gcTime: 0,
  });
  const value = typed ?? (now.data ? plain(now.data.currentQuantity) : slot ? "" : "0");
  const quantity = value.trim();
  const invalid = quantity !== "" && !isQuantity(quantity);

  const target: ShareTarget | null = slot
    ? shareTarget(slot)
    : account ? { ...shareTarget(sample), accountId: account.id, accountName: account.name, accountKind: account.kind, assetSlotId: null } : null;

  const change = useMutation({
    mutationFn: async (picked: ShareTarget): Promise<Shortage | Reduction | null> => {
      if (picked.assetSlotId !== null) {
        const preview = await previewShare(portfolio.id, picked.assetSlotId, quantity);
        if (!isZero(preview.decrease)) {
          return { target: picked, quantity, preview };
        }
        if (isZero(preview.increase)) {
          return null;
        }
      }
      return setShare(portfolio.id, picked, quantity);
    },
    onSuccess: (next) => {
      if (next === null) {
        void onSaved();
      } else if ("shortfall" in next) {
        onShortage(next);
      } else {
        setReduction(next);
      }
    },
  });
  const makeWhole = useMutation({
    mutationFn: (current: Allocation) => changeAllocation(current, { whole: true }),
    onSuccess: () => void onSaved(),
  });

  if (reduction) {
    return (
      <Modal title={sample.kind === "CASH" ? "출금하시겠습니까?" : "매도하시겠습니까?"} onClose={onClose}>
        <ReduceStep reduction={reduction} portfolio={portfolio} unit={unit} onSaved={onSaved} onBack={() => setReduction(null)} />
      </Modal>
    );
  }
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (target && quantity !== "" && !invalid) {
      change.mutate(target);
    }
  };
  // 이 계좌에 없는 자산은 0으로 바꿀 것이 없다.
  const nothing = slot === undefined && isZero(quantity);
  return (
    <Modal title={`${group.label} 수량 변경`} onClose={onClose}>
      <form onSubmit={submit} noValidate aria-label="수량 변경">
        <div className="form-grid">
          <div>
            <label htmlFor="share-account">계좌</label>
            <select id="share-account" autoFocus value={accountId} onChange={(event) => {
              setAccountId(event.target.value);
              setTyped(null);
              change.reset();
            }}>
              {accountId === "" && <option value="">계좌를 골라 주세요</option>}
              {choices.map((candidate) => (
                <option key={candidate.id} value={candidate.id}>{withKind(candidate.name, candidate.kind)}</option>
              ))}
            </select>
          </div>
          {accountId !== "" && (
            <div>
              <label htmlFor="share-quantity">{sample.kind === "CASH" ? "이 계좌에서 담을 금액" : "이 계좌에서 담을 수량"}</label>
              <input id="share-quantity" inputMode="decimal" autoComplete="off" value={value} aria-invalid={invalid}
                onChange={(event) => setTyped(event.target.value)} />
            </div>
          )}
        </div>
        {accountId !== "" && (
          <p className="hint">
            {slot === undefined
              ? "이 계좌에는 없는 자산입니다. 담으려면 매수하거나 입금해야 합니다."
              : now.data && `이 포트폴리오 ${formatDecimal(now.data.currentQuantity)} · 미배정 ${formatDecimal(now.data.unallocatedQuantity)} · 계좌 보유 ${formatDecimal(now.data.heldQuantity)} (${unit})`}
          </p>
        )}
        <p className="hint">
          늘리면 미배정에서 먼저 담고, 모자란 만큼만 {sample.kind === "CASH" ? "입금" : "매수"}할지 묻습니다. 줄이면 줄인 만큼{" "}
          {sample.kind === "CASH" ? "출금으로" : "매도로"} 기록할지 묻습니다.
        </p>
        {invalid && <p className="form-error" role="alert">0 이상의 숫자만 넣을 수 있습니다.</p>}
        {[now, change, makeWhole].map((step, index) => step.isError && (
          <p key={index} className="form-error" role="alert">{errorMessage(step.error)}</p>
        ))}
        <div className="actions">
          <button type="button" className="secondary" onClick={onClose}>취소</button>
          {slot && allocation && allocation.quantity !== null && slot.allocations.length === 1 && (
            <button type="button" className="secondary" disabled={makeWhole.isPending} onClick={() => makeWhole.mutate(allocation)}>
              전량 배정으로 바꾸기
            </button>
          )}
          <button type="submit" disabled={!target || quantity === "" || invalid || nothing || change.isPending}>변경</button>
        </div>
      </form>
    </Modal>
  );
}

/** 줄인 만큼 매도(출금)로 기록한다. 원하면 자산은 그대로 두고 배정만 줄일 수도 있다. */
function ReduceStep({ reduction, portfolio, unit, onSaved, onBack }: {
  reduction: Reduction; portfolio: ShortagePortfolio; unit: string; onSaved: () => unknown; onBack: () => void }) {
  const { target, quantity, preview } = reduction;
  // 전량 배정은 보유를 그대로 따라가므로 줄일 배정을 따로 고르지 않는다.
  const partialId = preview.whole || preview.allocationId === null ? undefined : preview.allocationId;
  const withdraw = useMutation({
    mutationFn: () => {
      const body: TransactionInput = {
        accountId: target.accountId, entryType: "CASH_OUT", tradeDate: today(), currency: target.currency, cashAmount: preview.decrease,
      };
      return recordTransaction(partialId ? { ...body, allocationReductions: [{ allocationId: partialId, quantity: preview.decrease }] } : body);
    },
    onSuccess: () => void onSaved(),
  });
  const release = useMutation({
    mutationFn: async () => {
      const current = (await listAllocations(portfolio.id, true)).find((row) => row.assetSlotId === target.assetSlotId);
      if (current) {
        await (isZero(quantity) ? endAllocation(current) : changeAllocation(current, { quantity }));
      }
    },
    onSuccess: () => void onSaved(),
  });
  const toUnallocated = (
    <button type="button" className="secondary" disabled={release.isPending} onClick={() => release.mutate()}>
      미배정으로 전환
    </button>
  );
  return (
    <>
      <p>
        {portfolio.name}의 몫이 {formatDecimal(preview.currentQuantity)}에서 {formatDecimal(quantity)}(으)로{" "}
        <strong>{formatDecimal(preview.decrease)}{unit === "주" ? "" : " "}{unit}</strong> 줄어듭니다. 동의하면 {target.accountName}에{" "}
        {target.instrument ? "매도로" : "오늘 날짜의 출금으로"} 기록합니다.
      </p>
      <p className="hint">기록만 합니다. 실제 {target.instrument ? "주문은 나가지" : "이체는 일어나지"} 않습니다.</p>
      <p className="hint">
        <strong>미배정으로 전환</strong>을 누르면 {target.instrument ? "팔지" : "출금하지"} 않고 이 포트폴리오에서만 빼고, 자산은 계좌에 그대로 둡니다.
      </p>
      {release.isError && <p className="form-error" role="alert">{errorMessage(release.error)}</p>}
      {target.instrument ? (
        <TransactionForm
          accountId={target.accountId}
          sale={{ instrument: target.instrument, quantity: preview.decrease, allocationId: partialId }}
          otherAction={toUnallocated}
          onSaved={onSaved}
          onCancel={onBack}
        />
      ) : (
        <>
          {withdraw.isError && <p className="form-error" role="alert">{errorMessage(withdraw.error)}</p>}
          <div className="actions">
            <button type="button" className="secondary" onClick={onBack}>취소</button>
            {toUnallocated}
            <button type="button" disabled={withdraw.isPending} onClick={() => withdraw.mutate()}>동의하고 출금</button>
          </div>
        </>
      )}
    </>
  );
}

/** 여러 계좌에 나뉜 자산을 해제할 때 어느 계좌의 배정인지 고른다. */
export function ReleaseDialog({ group, allocations, onSaved, onClose }: {
  group: ShareGroup; allocations: Map<string, Allocation>; onSaved: () => unknown; onClose: () => void }) {
  const [slotId, setSlotId] = useState("");
  const release = useMutation({ mutationFn: endAllocation, onSuccess: () => void onSaved() });
  const allocation = allocations.get(slotId);
  return (
    <Modal title={`${group.label} 배정 해제`} onClose={onClose}>
      <p>해제하면 이 포트폴리오에서 빠지고 자산은 계좌에 그대로 남습니다.</p>
      <div className="form-grid">
        <div>
          <label htmlFor="release-account">해제할 계좌</label>
          <select id="release-account" autoFocus value={slotId} onChange={(event) => setSlotId(event.target.value)}>
            {slotId === "" && <option value="">계좌를 골라 주세요</option>}
            {group.slots.map((slot) => (
              <option key={slot.assetSlotId} value={slot.assetSlotId}>{withKind(slot.accountName, slot.accountKind)}</option>
            ))}
          </select>
        </div>
      </div>
      {release.isError && <p className="form-error" role="alert">{errorMessage(release.error)}</p>}
      <div className="actions">
        <button type="button" className="secondary" onClick={onClose}>취소</button>
        <button type="button" disabled={!allocation || release.isPending} onClick={() => allocation && release.mutate(allocation)}>해제</button>
      </div>
    </Modal>
  );
}
