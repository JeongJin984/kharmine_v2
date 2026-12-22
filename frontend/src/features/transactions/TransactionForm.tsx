import { useMutation, useQuery } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { useLocation } from "react-router";
import {
  type EntryType,
  type Instrument,
  type TransactionInput,
  previewTransaction,
  recordTransaction,
  searchInstruments,
} from "../../api/ledger";
import { ENTRY_TYPE_LABEL, formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";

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

function today(): string {
  // 서비스 날짜(Asia/Seoul) 기준 오늘. 서버가 미래 날짜를 거부한다.
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Seoul" }).format(new Date());
}

/**
 * S14 거래 입력: 유형 선택 → 유형별 입력란 → 결과 미리보기 → 저장.
 * 미리보기와 검증은 서버가 한다. 숫자는 글자 그대로 보낸다.
 */
export function TransactionForm({ accountId, onSaved }: { accountId: string; onSaved: () => unknown }) {
  const { hash } = useLocation();
  const [entryType, setEntryType] = useState<EntryType>("BUY");
  const [tradeDate, setTradeDate] = useState(today);
  const [instrumentQuery, setInstrumentQuery] = useState("");
  const [instrument, setInstrument] = useState<Instrument | null>(null);
  const [currency, setCurrency] = useState("KRW");
  const [quantity, setQuantity] = useState("");
  const [unitPrice, setUnitPrice] = useState("");
  const [feeAmount, setFeeAmount] = useState("");
  const [taxAmount, setTaxAmount] = useState("");
  const [cashAmount, setCashAmount] = useState("");
  const [adjustmentTarget, setAdjustmentTarget] = useState("");
  const [adjustCash, setAdjustCash] = useState(false);
  const [note, setNote] = useState("");

  const needsInstrument = NEEDS_INSTRUMENT.includes(entryType) || (entryType === "ADJUSTMENT" && !adjustCash);
  const instruments = useQuery({
    queryKey: ["instruments", instrumentQuery],
    queryFn: () => searchInstruments(instrumentQuery),
    enabled: needsInstrument && instrument === null && instrumentQuery.trim().length >= 1,
  });

  function input(): TransactionInput {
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

  const preview = useMutation({ mutationFn: () => previewTransaction(input()) });
  const save = useMutation({
    mutationFn: () => recordTransaction(input()),
    onSuccess: () => {
      setQuantity("");
      setUnitPrice("");
      setFeeAmount("");
      setTaxAmount("");
      setCashAmount("");
      setAdjustmentTarget("");
      setNote("");
      preview.reset();
      void onSaved();
    },
  });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }

  function changeType(next: EntryType) {
    setEntryType(next);
    preview.reset();
    save.reset();
  }

  const missingInstrument = needsInstrument && instrument === null;
  const error = save.isError ? save.error : preview.isError ? preview.error : null;

  return (
    <form onSubmit={onSubmit} noValidate className="card" aria-label="거래 입력">
      <h2>거래 입력</h2>
      <div className="form-grid">
        <div>
          <label htmlFor="tx-type">유형</label>
          <select id="tx-type" autoFocus={hash === "#transaction"} value={entryType} onChange={(event) => changeType(event.target.value as EntryType)}>
            {TYPES.map((type) => (
              <option key={type} value={type}>
                {ENTRY_TYPE_LABEL[type]}
              </option>
            ))}
          </select>
        </div>
        <div>
          <label htmlFor="tx-date">날짜</label>
          <input id="tx-date" type="date" value={tradeDate} max={today()} onChange={(event) => setTradeDate(event.target.value)} />
        </div>

        {entryType === "ADJUSTMENT" && (
          <div>
            <label className="inline">
              <input type="checkbox" checked={adjustCash} onChange={(event) => setAdjustCash(event.target.checked)} />{" "}
              현금을 맞춥니다(끄면 종목 수량)
            </label>
          </div>
        )}

        {needsInstrument && (
          <div className="wide">
            <label htmlFor="tx-instrument">종목 (코드나 이름으로 검색)</label>
            {instrument ? (
              <p className="picked">
                {instrument.name} ({instrument.symbol}, {instrument.market}, {instrument.currency}){" "}
                <button type="button" className="link" onClick={() => setInstrument(null)}>
                  바꾸기
                </button>
              </p>
            ) : (
              <>
                <input
                  id="tx-instrument"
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
            <label htmlFor="tx-currency">통화</label>
            <input id="tx-currency" value={currency} maxLength={3} onChange={(event) => setCurrency(event.target.value)} />
          </div>
        )}

        {NEEDS_QUANTITY.includes(entryType) && (
          <>
            <div>
              <label htmlFor="tx-quantity">수량</label>
              <input id="tx-quantity" inputMode="decimal" value={quantity} onChange={(event) => setQuantity(event.target.value)} />
            </div>
            <div>
              <label htmlFor="tx-price">{entryType === "OPENING_POSITION" ? "평균 단가 (선택)" : "단가"}</label>
              <input id="tx-price" inputMode="decimal" value={unitPrice} onChange={(event) => setUnitPrice(event.target.value)} />
            </div>
          </>
        )}
        {(entryType === "BUY" || entryType === "SELL") && (
          <>
            <div>
              <label htmlFor="tx-fee">수수료 (선택)</label>
              <input id="tx-fee" inputMode="decimal" value={feeAmount} onChange={(event) => setFeeAmount(event.target.value)} />
            </div>
            <div>
              <label htmlFor="tx-tax">세금 (선택)</label>
              <input id="tx-tax" inputMode="decimal" value={taxAmount} onChange={(event) => setTaxAmount(event.target.value)} />
            </div>
          </>
        )}
        {NEEDS_CASH_AMOUNT.includes(entryType) && (
          <div>
            <label htmlFor="tx-cash">금액</label>
            <input id="tx-cash" inputMode="decimal" value={cashAmount} onChange={(event) => setCashAmount(event.target.value)} />
          </div>
        )}
        {entryType === "ADJUSTMENT" && (
          <div>
            <label htmlFor="tx-target">{adjustCash ? "맞출 현금 금액" : "맞출 수량"}</label>
            <input
              id="tx-target"
              inputMode="decimal"
              value={adjustmentTarget}
              onChange={(event) => setAdjustmentTarget(event.target.value)}
            />
          </div>
        )}
        <div className="wide">
          <label htmlFor="tx-note">{entryType === "ADJUSTMENT" ? "사유" : "메모 (선택)"}</label>
          <input id="tx-note" value={note} maxLength={200} onChange={(event) => setNote(event.target.value)} />
        </div>
      </div>

      {preview.data && (
        <p className="form-info" role="status">
          저장하면:{" "}
          {preview.data.resultingQuantity !== null && `보유 수량 ${formatDecimal(preview.data.resultingQuantity)}`}
          {preview.data.resultingQuantity !== null && preview.data.resultingCash !== null && ", "}
          {preview.data.resultingCash !== null &&
            `현금 ${formatDecimal(preview.data.resultingCash)} ${preview.data.cashCurrency ?? ""}`}
        </p>
      )}
      {error !== null && (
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
        <button type="button" className="secondary" disabled={preview.isPending || missingInstrument} onClick={() => preview.mutate()}>
          결과 미리보기
        </button>
        <button type="submit" disabled={save.isPending || missingInstrument}>
          {save.isPending ? "저장 중…" : "저장"}
        </button>
      </div>
    </form>
  );
}
