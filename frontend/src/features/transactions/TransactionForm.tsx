import { useMutation, useQuery } from "@tanstack/react-query";
import { type FormEvent, type ReactNode, useEffect, useState } from "react";
import { useLocation } from "react-router";
import {
  type EntryType,
  type Instrument,
  type Transaction,
  type TransactionInput,
  correctTransaction,
  fetchCurrentPrice,
  listAccounts,
  previewTransaction,
  recordTransaction,
  searchInstruments,
} from "../../api/ledger";
import { ApiError } from "../../api/client";
import { KindMismatchAlert, isKindMismatch, withKind } from "../../shared/AccountKind";
import { ENTRY_TYPE_LABEL, formatDateTime, formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { listPortfolios } from "../../api/portfolios";
import { FxNote } from "./FxNote";
import { AllocationReductions, isZero } from "./AllocationReductions";

const TYPES: EntryType[] = [
  "BUY",
  "SELL",
  "CASH_IN",
  "CASH_OUT",
  "OPENING_POSITION",
  "DIVIDEND",
  "FEE",
  "TAX",
  "ADJUSTMENT",
];

const NEEDS_INSTRUMENT: EntryType[] = ["BUY", "SELL", "OPENING_POSITION", "DIVIDEND"];
const NEEDS_QUANTITY: EntryType[] = ["BUY", "SELL", "OPENING_POSITION"];
const NEEDS_CASH_AMOUNT: EntryType[] = ["CASH_IN", "CASH_OUT", "DIVIDEND", "FEE", "TAX"];

type PickedInstrument = Pick<Instrument, "id" | "name" | "currency"> & { symbol: string | null; market?: string };

function pickedFrom(transaction: Transaction): PickedInstrument | null {
  return transaction.instrumentId === null
    ? null
    : {
        id: transaction.instrumentId,
        name: transaction.instrumentName ?? "선택한 종목",
        symbol: transaction.symbol,
        currency: transaction.currency,
      };
}

/** 서버의 "10.0000000000"을 입력란에 "10"으로 보여 준다. 쉼표는 넣지 않는다. */
function plain(value: string | null | undefined): string {
  return value === null || value === undefined ? "" : formatDecimal(value).replaceAll(",", "");
}

export function today(): string {
  // 서비스 날짜(Asia/Seoul) 기준 오늘. 서버가 미래 날짜를 거부한다.
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Seoul" }).format(new Date());
}

/** 입력을 멈춘 뒤의 값. 글자마다 서버에 묻지 않게 한다. */
function useSettled(value: string): string {
  const [settled, setSettled] = useState(value);
  useEffect(() => {
    const timer = window.setTimeout(() => setSettled(value), 400);
    return () => window.clearTimeout(timer);
  }, [value]);
  return settled;
}

/** 저장 방식: 그대로 / 모자란 현금을 입금으로 함께 기록 / 현금 반영 없이. */
type SaveMode = "AS_IS" | "DEPOSIT" | "NO_CASH";

/**
 * S14 거래 입력: 유형 선택 → 유형별 입력란 → 결과 미리보기 → 저장.
 * 미리보기와 검증은 서버가 한다. 숫자는 글자 그대로 보낸다.
 * `editing`을 주면 그 거래를 정정한다(새 리비전). 미리보기는 새 거래 기준이라 정정에서는 보여 주지 않는다.
 */
export function TransactionForm({
  accountId,
  onSaved,
  editing,
  purchase,
  sale,
  otherAction,
  onCancel,
}: {
  accountId: string;
  onSaved: () => unknown;
  editing?: Transaction;
  /** 포트폴리오에서 모자란 만큼 사는 매수. 종목과 수량이 정해져 있고, 저장하면 그 포트폴리오에 담긴다. */
  purchase?: { instrument: PickedInstrument; quantity: string; portfolioId: string; portfolioQuantity: string; restAccountId?: string };
  /** 포트폴리오의 몫을 줄이는 매도. 종목과 수량이 정해져 있다. 나눠 배정했으면 줄일 배정도 정해져 있다. */
  sale?: { instrument: PickedInstrument; quantity: string; allocationId?: string };
  /** 취소와 저장 사이에 두는 다른 버튼. */
  otherAction?: ReactNode;
  onCancel?: () => void;
}) {
  const fixed = purchase ?? sale;
  const { hash } = useLocation();
  // 입력 폼과 정정 폼이 한 화면에 함께 있을 수 있다.
  const id = editing ? "tx-edit" : purchase ? "tx-buy" : sale ? "tx-sell" : "tx";
  const [entryType, setEntryType] = useState<EntryType>(editing?.entryType ?? (sale ? "SELL" : "BUY"));
  const [tradeDate, setTradeDate] = useState(editing?.tradeDate ?? today);
  const [instrumentQuery, setInstrumentQuery] = useState("");
  const [instrument, setInstrument] = useState<PickedInstrument | null>(
    editing ? pickedFrom(editing) : (fixed?.instrument ?? null));
  const [currency, setCurrency] = useState(editing?.currency ?? "KRW");
  const [quantity, setQuantity] = useState(plain(editing?.quantity ?? fixed?.quantity));
  const [portfolioId, setPortfolioId] = useState("");
  // null이면 사용자가 아직 손대지 않은 것이다. 그때만 현재가를 자동으로 채운다.
  const [typedPrice, setTypedPrice] = useState<string | null>(editing ? plain(editing.unitPrice) : null);
  const [feeAmount, setFeeAmount] = useState(plain(editing?.feeAmount));
  const [taxAmount, setTaxAmount] = useState(plain(editing?.taxAmount));
  const [cashAmount, setCashAmount] = useState(plain(editing?.cashAmount));
  const [adjustmentTarget, setAdjustmentTarget] = useState(plain(editing?.adjustmentTarget));
  const [adjustCash, setAdjustCash] = useState(editing?.entryType === "ADJUSTMENT" && editing.instrumentId === null);
  const [note, setNote] = useState(editing?.note ?? "");
  const [reductions, setReductions] = useState<Record<string, string>>(
    sale?.allocationId ? { [sale.allocationId]: sale.quantity } : {});

  const needsInstrument = NEEDS_INSTRUMENT.includes(entryType) || (entryType === "ADJUSTMENT" && !adjustCash);
  const instruments = useQuery({
    queryKey: ["instruments", instrumentQuery],
    queryFn: () => searchInstruments(instrumentQuery),
    enabled: needsInstrument && instrument === null && instrumentQuery.trim().length >= 1,
  });

  const choosesPortfolio = entryType === "BUY" && !editing && !purchase;
  const portfolios = useQuery({ queryKey: ["portfolios", "choices"], queryFn: listPortfolios, enabled: choosesPortfolio });
  const accounts = useQuery({ queryKey: ["accounts", "all"], queryFn: () => listAccounts(), enabled: choosesPortfolio });
  const accountKind = accounts.data?.find((account) => account.id === accountId)?.kind;
  // 이 계좌와 구분이 같거나 아직 비어 있는 포트폴리오에만 담을 수 있다.
  const destinations = (portfolios.data ?? []).filter((portfolio) =>
    portfolio.status !== "ARCHIVED" && (!portfolio.kind || !accountKind || portfolio.kind === accountKind));

  const needsPrice = NEEDS_QUANTITY.includes(entryType);
  const quote = useQuery({
    queryKey: ["quote", instrument?.id],
    queryFn: () => fetchCurrentPrice(instrument?.id ?? ""),
    enabled: needsPrice && instrument !== null,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
    retry: false,
  });
  const currentPrice = quote.data?.price ?? null;
  // 오늘 한 매수·매도에만 자동으로 채운다. 지난 거래의 체결가나 평균 단가는 현재가와 다르다.
  const autoFills =
    (entryType === "BUY" || entryType === "SELL") && tradeDate === today() && quote.data?.freshness === "FRESH";
  // 포트폴리오에 모자란 만큼 추가할 때는 언제나 현재가로 산다 (ADR 0024).
  const unitPrice = purchase ? plain(currentPrice) : (typedPrice ?? (autoFills ? plain(currentPrice) : ""));

  function input(mode: SaveMode = "AS_IS"): TransactionInput {
    const body: TransactionInput = {
      accountId,
      entryType,
      tradeDate,
      currency: needsInstrument && instrument ? instrument.currency : currency.trim().toUpperCase(),
    };
    if (needsInstrument && instrument) {
      body.instrumentId = instrument.id;
    }
    if (NEEDS_QUANTITY.includes(entryType)) {
      body.quantity = quantity.trim();
      if (unitPrice.trim() !== "") {
        body.unitPrice = unitPrice.trim();
      }
    }
    if (entryType === "BUY" || entryType === "SELL") {
      if (feeAmount.trim() !== "") {
        body.feeAmount = feeAmount.trim();
      }
      if (taxAmount.trim() !== "") {
        body.taxAmount = taxAmount.trim();
      }
      if (editing?.entryType === entryType) {
        // 정정할 때 현금 반영 여부는 원래 거래를 따른다(계좌 기본값이 그 뒤에 바뀌었을 수 있다).
        body.affectsCash = editing.affectsCash;
      }
      if (mode === "NO_CASH") {
        body.affectsCash = false;
      } else if (mode === "DEPOSIT") {
        body.depositShortfall = true;
      }
    }
    if (NEEDS_CASH_AMOUNT.includes(entryType)) {
      body.cashAmount = cashAmount.trim();
    }
    if (entryType === "ADJUSTMENT") {
      body.adjustmentTarget = adjustmentTarget.trim();
    }
    if (note.trim() !== "") {
      body.note = note.trim();
    }
    return body;
  }

  function withReductions(body: TransactionInput): TransactionInput {
    const chosen = Object.entries(reductions)
      .filter(([, value]) => value.trim() !== "" && !isZero(value))
      .map(([allocationId, value]) => ({ allocationId, quantity: value.trim() }));
    // 현금을 반영하지 않는 매수는 줄어드는 자산이 없다.
    const nothingDecreases = body.entryType === "BUY" && body.affectsCash === false;
    return editing || chosen.length === 0 || nothingDecreases ? body : { ...body, allocationReductions: chosen };
  }

  /** 산 수량을 바로 담을 포트폴리오. */
  function intoPortfolio(fixWhole: boolean): Partial<TransactionInput> {
    const destination = purchase
      ? {
          portfolioId: purchase.portfolioId, portfolioQuantity: purchase.portfolioQuantity,
          ...(purchase.restAccountId && { portfolioRestAccountId: purchase.restAccountId }),
        }
      : choosesPortfolio && portfolioId !== "" ? { portfolioId } : {};
    return fixWhole ? { ...destination, fixWholeAllocation: true } : destination;
  }

  const preview = useMutation({ mutationFn: () => previewTransaction(withReductions(input())) });
  // 필요한 값이 다 있으면 거래 대금, 모자란 현금, 줄여야 할 배정을 서버가 계산한다. 정정은 미리보기를 지원하지 않는다.
  const complete = needsPrice
    ? instrument !== null && quantity.trim() !== "" && unitPrice.trim() !== ""
    : entryType === "ADJUSTMENT"
      ? adjustmentTarget.trim() !== "" && note.trim() !== "" && (adjustCash || instrument !== null)
      : cashAmount.trim() !== "" && (!needsInstrument || instrument !== null);
  const base = JSON.stringify(input());
  const estimateInput = useSettled(!editing && complete ? JSON.stringify([base, withReductions(input())]) : "");
  const estimate = useQuery({
    queryKey: ["transaction-estimate", estimateInput],
    queryFn: () => previewTransaction((JSON.parse(estimateInput) as [string, TransactionInput])[1]),
    // 줄일 수량만 바뀌면 새 답이 올 때까지 고르는 표를 그대로 둔다.
    placeholderData: (previous, query) => {
      const before = query?.queryKey[1];
      const sameBase = typeof before === "string" && before !== "" && estimateInput !== ""
        && (JSON.parse(before) as [string])[0] === (JSON.parse(estimateInput) as [string])[0];
      return sameBase ? previous : undefined;
    },
    enabled: estimateInput !== "",
    gcTime: 0,
    refetchOnWindowFocus: false,
    retry: false,
  });
  const save = useMutation({
    mutationFn: ({ mode, fixWhole = false }: { mode: SaveMode; fixWhole?: boolean }) =>
      editing
        ? correctTransaction(editing, input(mode))
        : recordTransaction({ ...withReductions(input(mode)), ...intoPortfolio(fixWhole) }),
    onSuccess: () => {
      setQuantity("");
      setTypedPrice(editing ? "" : null);
      setFeeAmount("");
      setTaxAmount("");
      setCashAmount("");
      setAdjustmentTarget("");
      setNote("");
      setReductions({});
      preview.reset();
      void onSaved();
    },
  });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    save.mutate({ mode: "AS_IS" });
  }

  function changeType(next: EntryType) {
    setEntryType(next);
    setReductions({});
    preview.reset();
    save.reset();
  }

  const missingInstrument = needsInstrument && instrument === null;
  const error = save.isError ? save.error : preview.isError ? preview.error : null;
  const refusedForCash = save.error instanceof ApiError && save.error.code === "NEGATIVE_CASH" ? save.error : null;
  const refusedForWhole = save.error instanceof ApiError && save.error.code === "ALLOCATION_CONFLICT" ? save.error : null;
  const shortfall = estimate.data ? estimate.data.cashShortfall : (refusedForCash?.details.shortfall ?? null);
  const impacts = estimate.data?.allocationImpacts ?? [];
  const shortfallCurrency = estimate.data?.cashCurrency ?? refusedForCash?.details.currency ?? "";

  return (
    <form onSubmit={onSubmit} noValidate className="card" aria-label={editing ? "거래 정정" : purchase ? "매수 기록" : sale ? "매도 기록" : "거래 입력"}>
      {!fixed && <h2>{editing ? "거래 정정" : "거래 입력"}</h2>}
      {editing && <p className="muted">정정 전 내용은 이력에 남습니다.</p>}
      <div className="form-grid">
        {!fixed && <div>
          <label htmlFor={`${id}-type`}>유형</label>
          <select id={`${id}-type`} autoFocus={editing !== undefined || hash === "#transaction"} value={entryType} onChange={(event) => changeType(event.target.value as EntryType)}>
            {TYPES.map((type) => (
              <option key={type} value={type}>
                {ENTRY_TYPE_LABEL[type]}
              </option>
            ))}
          </select>
        </div>}
        <div>
          <label htmlFor={`${id}-date`}>날짜</label>
          <input id={`${id}-date`} type="date" readOnly={fixed !== undefined} value={tradeDate} max={today()} onChange={(event) => setTradeDate(event.target.value)} />
        </div>

        {entryType === "ADJUSTMENT" && (
          <div>
            <label className="inline">
              <input type="checkbox" checked={adjustCash} onChange={(event) => setAdjustCash(event.target.checked)} />{" "}
              현금을 맞춥니다(끄면 종목 수량)
            </label>
          </div>
        )}

        {needsInstrument && !fixed && (
          <div className="wide">
            <label htmlFor={`${id}-instrument`}>종목 (코드나 이름으로 검색)</label>
            {instrument ? (
              <p className="picked">
                {instrument.name} ({[instrument.symbol, instrument.market, instrument.currency].filter(Boolean).join(", ")}){" "}
                <button type="button" className="link" onClick={() => {
                    setInstrument(null);
                    setTypedPrice(null);
                    setReductions({});
                  }}>
                  바꾸기
                </button>
              </p>
            ) : (
              <>
                <input
                  id={`${id}-instrument`}
                  value={instrumentQuery}
                  autoComplete="off"
                  onChange={(event) => setInstrumentQuery(event.target.value)}
                />
                {instruments.data && instruments.data.length === 0 && (
                  <p className="hint">검색 결과가 없습니다. 카탈로그에 있는 종목만 입력할 수 있습니다.</p>
                )}
                {instruments.data && instruments.data.length > 0 && (
                  <ul className="choices">
                    {instruments.data.map((candidate) => (
                      <li key={candidate.id}>
                        <button type="button" className="link" onClick={() => setInstrument(candidate)}>
                          {candidate.name} ({candidate.symbol}, {candidate.market}, {candidate.currency})
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </>
            )}
          </div>
        )}

        {!needsInstrument && (
          <div>
            <label htmlFor={`${id}-currency`}>통화</label>
            <input id={`${id}-currency`} value={currency} maxLength={3} onChange={(event) => setCurrency(event.target.value)} />
          </div>
        )}

        {NEEDS_QUANTITY.includes(entryType) && (
          <>
            <div>
              <label htmlFor={`${id}-quantity`}>수량</label>
              <input id={`${id}-quantity`} inputMode="decimal" readOnly={fixed !== undefined} value={quantity} onChange={(event) => setQuantity(event.target.value)} />
            </div>
            <div>
              <label htmlFor={`${id}-price`}>{entryType === "OPENING_POSITION" ? "평균 단가 (선택)" : "단가"}</label>
              <input id={`${id}-price`} inputMode="decimal" readOnly={purchase !== undefined} value={unitPrice} onChange={(event) => setTypedPrice(event.target.value)} />
              {instrument && (
                <p className="hint">
                  {quote.isPending ? "현재가를 받는 중…" : currentPrice === null ? (
                    purchase
                      ? <>
                          현재가를 받지 못해 추가할 수 없습니다.{" "}
                          <button type="button" className="link" onClick={() => void quote.refetch()}>다시 받기</button>
                        </>
                      : "현재가를 받지 못했습니다. 직접 입력해 주세요."
                  ) : (
                    <>
                      현재가 {formatDecimal(currentPrice)} {quote.data?.currency}
                      {quote.data?.priceSource === "MOCK" && " · 데모"}
                      {quote.data?.freshness === "STALE" && " · 오래된 시세"} ({formatDateTime(quote.data?.priceAsOf)}){" "}
                      {!purchase && <button type="button" className="link" onClick={() => setTypedPrice(plain(currentPrice))}>
                        현재가로 채우기
                      </button>}
                    </>
                  )}
                </p>
              )}
            </div>
          </>
        )}
        {(entryType === "BUY" || entryType === "SELL") && (
          <>
            <div>
              <label htmlFor={`${id}-fee`}>수수료 (선택)</label>
              <input id={`${id}-fee`} inputMode="decimal" value={feeAmount} onChange={(event) => setFeeAmount(event.target.value)} />
            </div>
            <div>
              <label htmlFor={`${id}-tax`}>세금 (선택)</label>
              <input id={`${id}-tax`} inputMode="decimal" value={taxAmount} onChange={(event) => setTaxAmount(event.target.value)} />
            </div>
          </>
        )}
        {choosesPortfolio && destinations.length > 0 && (
          <div>
            <label htmlFor={`${id}-portfolio`}>담을 포트폴리오 (선택)</label>
            <select id={`${id}-portfolio`} value={portfolioId} onChange={(event) => setPortfolioId(event.target.value)}>
              <option value="">미배정으로 두기</option>
              {destinations.map((portfolio) => (
                <option key={portfolio.portfolioId} value={portfolio.portfolioId}>{withKind(portfolio.name, portfolio.kind)}</option>
              ))}
            </select>
          </div>
        )}
        {NEEDS_CASH_AMOUNT.includes(entryType) && (
          <div>
            <label htmlFor={`${id}-cash`}>금액</label>
            <input id={`${id}-cash`} inputMode="decimal" value={cashAmount} onChange={(event) => setCashAmount(event.target.value)} />
          </div>
        )}
        {entryType === "ADJUSTMENT" && (
          <div>
            <label htmlFor={`${id}-target`}>{adjustCash ? "맞출 현금 금액" : "맞출 수량"}</label>
            <input
              id={`${id}-target`}
              inputMode="decimal"
              value={adjustmentTarget}
              onChange={(event) => setAdjustmentTarget(event.target.value)}
            />
          </div>
        )}
        {!fixed && <div className="wide">
          <label htmlFor={`${id}-note`}>{entryType === "ADJUSTMENT" ? "사유" : "메모 (선택)"}</label>
          <input id={`${id}-note`} value={note} maxLength={200} onChange={(event) => setNote(event.target.value)} />
        </div>}
      </div>

      {estimateInput !== "" && estimate.data?.tradeAmount && instrument && (
        <p className="summary-line">
          거래 대금 <strong>{formatDecimal(estimate.data.tradeAmount)} {instrument.currency}</strong>{" "}
          <span className="muted">수량 × 단가{(entryType === "BUY" || entryType === "SELL") && ", 수수료·세금 제외"}</span>
        </p>
      )}
      {preview.data && (
        <p className="form-info" role="status">
          저장하면:{" "}
          {preview.data.resultingQuantity !== null && `보유 수량 ${formatDecimal(preview.data.resultingQuantity)}`}
          {preview.data.resultingQuantity !== null && preview.data.resultingCash !== null && ", "}
          {preview.data.resultingCash !== null &&
            `현금 ${formatDecimal(preview.data.resultingCash)} ${preview.data.cashCurrency ?? ""}`}
        </p>
      )}
      {!sale && impacts.map((impact) => (
        <AllocationReductions
          key={impact.assetSlotId}
          impact={impact}
          assetLabel={impact.kind === "CASH" ? `현금 (${estimate.data?.cashCurrency ?? ""})` : (instrument?.name ?? "종목")}
          values={reductions}
          onChange={(allocationId, value) => setReductions((current) => ({ ...current, [allocationId]: value }))}
        />
      ))}
      {shortfall !== null && (
        <div className="form-error" role="alert">
          <p>
            현금이 {formatDecimal(shortfall)} {shortfallCurrency} {entryType === "BUY" && !editing ? "부족합니다. 입금하시겠습니까?" : "부족해 저장할 수 없습니다."}
          </p>
          {estimate.data && <FxNote preview={estimate.data} currency={shortfallCurrency} />}
          {entryType === "BUY" ? (
            <div className="actions">
              {!editing && (
                <button type="button" className="secondary" disabled={save.isPending} onClick={() => save.mutate({ mode: "DEPOSIT" })}>
                  부족한 만큼 입금으로 기록하고 저장
                </button>
              )}
              <button type="button" className="secondary" disabled={save.isPending} onClick={() => save.mutate({ mode: "NO_CASH" })}>
                현금 반영 없이 저장
              </button>
            </div>
          ) : (
            <p>빠진 입금이 있으면 먼저 기록해 주세요.</p>
          )}
        </div>
      )}
      {refusedForWhole && !editing && (
        <div className="form-error" role="alert">
          <p>{errorMessage(refusedForWhole)}</p>
          <div className="actions">
            <button type="button" className="secondary" disabled={save.isPending}
              onClick={() => save.mutate({ mode: save.variables?.mode ?? "AS_IS", fixWhole: true })}>
              그 배정을 고정하고 저장
            </button>
          </div>
        </div>
      )}
      <KindMismatchAlert error={save.error} onClose={() => save.reset()} />
      {error !== null && !isKindMismatch(error) && !(refusedForCash && shortfall !== null) && !(refusedForWhole && !editing) && (
        <p className="form-error" role="alert">
          {errorMessage(error)}
        </p>
      )}
      {save.isSuccess && error === null && (
        <p className="form-info" role="status">
          저장했습니다.
        </p>
      )}
      <div className="actions">
        {editing || fixed ? (
          <button type="button" className="secondary" onClick={onCancel}>
            취소
          </button>
        ) : (
          <button type="button" className="secondary" disabled={preview.isPending || missingInstrument} onClick={() => preview.mutate()}>
            결과 미리보기
          </button>
        )}
        {otherAction}
        {/* 현금이 모자라면 위의 두 버튼(입금·현금 반영 없이) 중에서 고른다. */}
        {!(entryType === "BUY" && !editing && shortfall !== null) && (
          <button type="submit" disabled={save.isPending || missingInstrument || (fixed !== undefined && unitPrice.trim() === "")}>
            {save.isPending ? "저장 중…" : editing ? "정정 저장" : purchase ? "동의하고 추가" : sale ? "동의하고 매도" : "저장"}
          </button>
        )}
      </div>
    </form>
  );
}
