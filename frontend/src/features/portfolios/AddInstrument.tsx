import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link } from "react-router";
import { fetchAssets, listAccounts, searchInstruments } from "../../api/ledger";
import { type PlanDraft, type PortfolioDetail, fetchPlanDraft, savePlanDraft } from "../../api/portfolios";
import { KindMismatchAlert, accountsFor, isKindMismatch, withKind } from "../../shared/AccountKind";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { formatDecimal, formatPct } from "../../shared/format";
import { allocationText } from "../assets/AssetTable";
import { errorMessage } from "../auth/formHelpers";
import { type PickedInstrument, type Shortage, ShortageDialog, setShare } from "./ShortageDialog";

function withTargets(draft: PlanDraft, targets: { key: string; targetWeightPct: string; tolerancePp: string | null }[]) {
  return {
    targets: targets.map(({ key, targetWeightPct, tolerancePp }) => ({ key, targetWeightPct, tolerancePp })),
    defaultTolerancePp: draft.defaultTolerancePp,
    reportTitle: draft.reportTitle,
    reportSummary: draft.reportSummary,
    thesisMarkdown: draft.thesisMarkdown ?? "",
    changeReason: draft.changeReason,
  };
}

/**
 * 종목 추가 (S08, ADR 0023): 보유하지 않은 종목도 고를 수 있다. 계획 초안에 목표 0%로 넣고, 담을 수량을 정하면
 * 보유분에서 담는다. 모자라면 매수로 기록할지 물어본 뒤에만 자산을 바꾼다. 아래에는 아직 보유하지 않은 종목을 보여 준다.
 */
export function AddInstrument({ detail }: { detail: PortfolioDetail }) {
  const portfolioId = detail.portfolio.portfolioId;
  const queryClient = useQueryClient();
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const [picked, setPicked] = useState<PickedInstrument | null>(null);
  const [chosenAccount, setChosenAccount] = useState("");
  const [quantity, setQuantity] = useState("");
  const [shortage, setShortage] = useState<Shortage | null>(null);
  const [done, setDone] = useState<string | null>(null);

  const draftKey = ["plan-draft", portfolioId];
  const draft = useQuery({ queryKey: draftKey, queryFn: () => fetchPlanDraft(portfolioId) });
  const results = useQuery({
    queryKey: ["instruments", query],
    queryFn: () => searchInstruments(query),
    enabled: open && picked === null && query.trim() !== "",
  });
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });
  const held = useQuery({
    queryKey: [...PRICED_DATA_KEY, "assets", "instrument", picked?.id],
    queryFn: () => fetchAssets({ view: "ACCOUNT", instrumentId: picked?.id }),
    enabled: picked !== null,
  });
  // 실물 포트폴리오는 실물 계좌에서만, 가상 포트폴리오는 가상 계좌에서만 담는다.
  const usable = accountsFor(accounts.data ?? [], detail.portfolio.kind);
  const slots = (held.data?.items ?? []).filter((item) => usable.some((candidate) => candidate.id === item.accountId));
  // 이미 가진 계좌를 먼저 고른다.
  const accountId = chosenAccount || (slots[0]?.accountId ?? usable[0]?.id ?? "");
  const account = usable.find((candidate) => candidate.id === accountId);
  const slot = slots.find((item) => item.accountId === accountId);

  function start(instrument: PickedInstrument | null) {
    setOpen(true);
    setPicked(instrument);
    setQuery("");
    setQuantity("");
    setChosenAccount("");
    setDone(null);
    add.reset();
  }
  async function finish(message: string) {
    setShortage(null);
    setOpen(false);
    setPicked(null);
    setDone(message);
    await queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
    await queryClient.invalidateQueries({ queryKey: ["allocations"] });
    await queryClient.invalidateQueries({ queryKey: ["transactions"] });
  }

  /** 초안에 없으면 목표 0%로 넣는다. 발행하기 전에는 지금 목표와 이탈이 바뀌지 않는다. */
  async function addToDraft(instrument: PickedInstrument) {
    const current = await fetchPlanDraft(portfolioId);
    const key = `SECURITY:${instrument.id}`;
    const saved = current.targets.some((target) => target.key === key)
      ? current
      : await savePlanDraft(portfolioId, current.version, withTargets(current, [
          ...current.targets, { key, targetWeightPct: "0", tolerancePp: null },
        ]));
    queryClient.setQueryData(draftKey, saved);
  }
  const add = useMutation({
    mutationFn: async ({ instrument, amount }: { instrument: PickedInstrument; amount: string }) => {
      await addToDraft(instrument);
      if (amount === "" || !account) {
        return null;
      }
      return setShare(portfolioId, {
        accountId: account.id, accountName: account.name, accountKind: account.kind, instrument, currency: instrument.currency, assetSlotId: slot?.assetSlotId ?? null,
      }, amount);
    },
    onSuccess: async (missing, { instrument, amount }) => {
      if (missing) {
        setShortage(missing);
      } else {
        await finish(amount === "" ? `${instrument.name}을(를) 계획 초안에 추가했습니다.` : `${instrument.name}을(를) 담았습니다.`);
      }
    },
  });
  const drop = useMutation({
    mutationFn: async (key: string) => {
      const current = await fetchPlanDraft(portfolioId);
      return savePlanDraft(portfolioId, current.version, withTargets(current, current.targets.filter((target) => target.key !== key)));
    },
    onSuccess: (saved) => queryClient.setQueryData(draftKey, saved),
  });

  const heldKeys = new Set(detail.holdings.filter((holding) => /[1-9]/.test(holding.quantity)).map((holding) => holding.key));
  const planned = detail.items.filter((item) => item.kind === "SECURITY" && !heldKeys.has(item.key));
  const plannedKeys = new Set(planned.map((item) => item.key));
  const missing = [
    ...planned.map((item) => ({ ...item, weight: item.targetWeightPct, draftOnly: false })),
    ...(draft.data?.targets ?? [])
      .filter((target) => target.kind === "SECURITY" && !heldKeys.has(target.key) && !plannedKeys.has(target.key))
      .map((target) => ({ ...target, weight: target.targetWeightPct, draftOnly: true })),
  ];

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (picked) {
      add.mutate({ instrument: picked, amount: quantity.trim() });
    }
  };

  return (
    <section aria-label="종목 추가">
      {!open && (
        <button type="button" onClick={() => start(null)}>
          종목 추가
        </button>
      )}
      {done && <p className="form-info" role="status">{done}</p>}
      {open && (
        <form className="card" onSubmit={submit} aria-label="종목 추가">
          <h2>종목 추가</h2>
          {picked === null ? (
            <div>
              <label htmlFor="add-instrument">추가할 종목 (코드나 이름으로 검색, 보유하지 않아도 됩니다)</label>
              <input id="add-instrument" autoFocus autoComplete="off" value={query} onChange={(event) => setQuery(event.target.value)} />
              {results.isError && <p className="form-error" role="alert">{errorMessage(results.error)}</p>}
              {results.data && (
                <ul className="choices">
                  {results.data.length === 0 && <li className="muted">찾는 종목이 없습니다.</li>}
                  {results.data.map((instrument) => (
                    <li key={instrument.id}>
                      <button type="button" className="link" onClick={() => setPicked(instrument)}>
                        {instrument.name} ({instrument.symbol}, {instrument.market}, {instrument.currency})
                      </button>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          ) : (
            <>
              <p className="picked">
                {picked.name} ({picked.symbol}, {picked.currency}){" "}
                <button type="button" className="link" onClick={() => setPicked(null)}>바꾸기</button>
              </p>
              {accounts.data?.length === 0 ? (
                <p className="hint">수량을 담으려면 먼저 <Link to="/accounts">계좌를 만들어</Link> 주세요.</p>
              ) : accounts.data && usable.length === 0 ? (
                <p className="form-info">
                  {detail.portfolio.kind === "REAL"
                    ? "실물 포트폴리오는 실물 계좌에서만 매수할 수 있는데, 사용 중인 실물 계좌가 없습니다."
                    : "가상 포트폴리오는 가상 계좌에서만 매수할 수 있는데, 사용 중인 가상 계좌가 없습니다."}{" "}
                  <Link to="/accounts">계좌로 가기</Link>
                </p>
              ) : (
                <div className="form-grid">
                  <div>
                    <label htmlFor="add-account">계좌</label>
                    <select id="add-account" value={accountId} onChange={(event) => setChosenAccount(event.target.value)}>
                      {usable.map((candidate) => <option key={candidate.id} value={candidate.id}>{withKind(candidate.name, candidate.kind)}</option>)}
                    </select>
                  </div>
                  <div>
                    <label htmlFor="add-quantity">이 포트폴리오에 담을 수량</label>
                    <input id="add-quantity" inputMode="decimal" value={quantity} onChange={(event) => setQuantity(event.target.value)} />
                    {held.data && (
                      <p className="hint">
                        {slot ? `보유 ${formatDecimal(slot.quantity)} · ${allocationText(slot)}` : "이 계좌에는 없는 종목입니다."}
                      </p>
                    )}
                  </div>
                </div>
              )}
              <p className="hint">계획 초안에 목표 0%로 들어갑니다. 비중은 투자 논리·계획에서 정합니다. 보유가 모자라면 매수로 기록할지 물어봅니다.</p>
            </>
          )}
          <KindMismatchAlert error={add.error} onClose={() => add.reset()} />
          {add.isError && !isKindMismatch(add.error) && <p className="form-error" role="alert">{errorMessage(add.error)}</p>}
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setOpen(false)}>취소</button>
            {picked && (
              <button type="button" className="secondary" disabled={add.isPending} onClick={() => add.mutate({ instrument: picked, amount: "" })}>
                수량은 나중에
              </button>
            )}
            {picked && (
              <button type="submit" disabled={add.isPending || held.isPending || quantity.trim() === "" || !account}>담기</button>
            )}
          </div>
        </form>
      )}
      {missing.length > 0 && (
        <>
          <h3>아직 보유하지 않은 종목</h3>
          <ul aria-label="아직 보유하지 않은 종목">
            {missing.map((item) => (
              <li key={item.key}>
                {item.name} ({item.symbol}) <span className="muted">{item.draftOnly ? "초안 " : ""}목표 {formatPct(item.weight)}%</span>{" "}
                <button
                  type="button"
                  className="link"
                  onClick={() => start({ id: item.instrumentId ?? "", name: item.name ?? "종목", symbol: item.symbol, currency: item.currency ?? "KRW" })}
                >
                  수량 담기
                </button>{" "}
                {item.draftOnly && (
                  <button type="button" className="link" disabled={drop.isPending} onClick={() => drop.mutate(item.key)}>초안에서 빼기</button>
                )}
              </li>
            ))}
          </ul>
          {drop.isError && <p className="form-error" role="alert">{errorMessage(drop.error)}</p>}
        </>
      )}
      {shortage && (
        <ShortageDialog
          shortage={shortage}
          portfolio={{ id: portfolioId, name: detail.portfolio.name, kind: detail.portfolio.kind }}
          onSaved={() => finish("자산에 추가하고 포트폴리오에 담았습니다.")}
          onClose={() => setShortage(null)}
        />
      )}
    </section>
  );
}
