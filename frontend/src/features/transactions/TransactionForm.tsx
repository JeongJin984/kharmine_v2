import { useMutation, useQuery } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { useLocation } from "react-router";
import {
  type EntryType,
  type Instrument,
  type Transaction,
  type TransactionInput,
  correctTransaction,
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

function today(): string {
  // 서비스 날짜(Asia/Seoul) 기준 오늘. 서버가 미래 날짜를 거부한다.
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Seoul" }).format(new Date());
}

/**
 * S14 거래 입력: 유형 선택 → 유형별 입력란 → 결과 미리보기 → 저장.
 * 미리보기와 검증은 서버가 한다. 숫자는 글자 그대로 보낸다.
 * `editing`을 주면 그 거래를 정정한다(새 리비전). 미리보기는 새 거래 기준이라 정정에서는 보여 주지 않는다.
 */
export function TransactionForm({
  accountId,
  onSaved,
  editing,
  onCancel,
}: {
  accountId: string;
  onSaved: () => unknown;
  editing?: Transaction;
  onCancel?: () => void;
}) {
  const { hash } = useLocation();
  // 입력 폼과 정정 폼이 한 화면에 함께 있을 수 있다.
  const id = editing ? "tx-edit" : "tx";
  const [entryType, setEntryType] = useState<EntryType>(editing?.entryType ?? "BUY");
  const [tradeDate, setTradeDate] = useState(editing?.tradeDate ?? today);
  const [instrumentQuery, setInstrumentQuery] = useState("");
  const [instrument, setInstrument] = useState<PickedInstrument | null>(editing ? pickedFrom(editing) : null);
  const [currency, setCurrency] = useState(editing?.currency ?? "KRW");
  const [quantity, setQuantity] = useState(plain(editing?.quantity));
  const [unitPrice, setUnitPrice] = useState(plain(editing?.unitPrice));
  const [feeAmount, setFeeAmount] = useState(plain(editing?.feeAmount));
  const [taxAmount, setTaxAmount] = useState(plain(editing?.taxAmount));
  const [cashAmount, setCashAmount] = useState(plain(editing?.cashAmount));
  const [adjustmentTarget, setAdjustmentTarget] = useState(plain(editing?.adjustmentTarget));
  const [adjustCash, setAdjustCash] = useState(editing?.entryType === "ADJUSTMENT" && editing.instrumentId === null);
  const [note, setNote] = useState(editing?.note ?? "");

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
      if (editing?.entryType === entryType) {
        // 정정할 때 현금 반영 여부는 원래 거래를 따른다(계좌 기본값이 그 뒤에 바뀌었을 수 있다).
        body.affectsCash = editing.affectsCash;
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
    mutationFn: () => (editing ? correctTransaction(editing, input()) : recordTransaction(input())),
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
    <form onSubmit={onSubmit} noValidate className="card" aria-label={editing ? "거래 정정" : "거래 입력"}>
      <h2>{editing ? "거래 정정" : "거래 입력"}</h2>
      {editing && <p className="muted">정정 전 내용은 이력에 남습니다.</p>}
      <div className="form-grid">
        <div>
          <label htmlFor={`${id}-type`}>유형</label>
          <select id={`${id}-type`} autoFocus={editing !== undefined || hash === "#transaction"} value={entryType} onChange={(event) => changeType(event.target.value as EntryType)}>
            {TYPES.map((type) => (
              <option key={type} value={type}>
                {ENTRY_TYPE_LABEL[type]}
              </option>
            ))}
          </select>
        </div>
        <div>
          <label htmlFor={`${id}-date`}>날짜</label>
          <input id={`${id}-date`} type="date" value={tradeDate} max={today()} onChange={(event) => setTradeDate(event.target.value)} />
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
            <label htmlFor={`${id}-instrument`}>종목 (코드나 이름으로 검색)</label>
            {instrument ? (
              <p className="picked">
                {instrument.name} ({[instrument.symbol, instrument.market, instrument.currency].filter(Boolean).join(", ")}){" "}
                <button type="button" className="link" onClick={() => setInstrument(null)}>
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
              <input id={`${id}-quantity`} inputMode="decimal" value={quantity} onChange={(event) => setQuantity(event.target.value)} />
            </div>
            <div>
              <label htmlFor={`${id}-price`}>{entryType === "OPENING_POSITION" ? "평균 단가 (선택)" : "단가"}</label>
              <input id={`${id}-price`} inputMode="decimal" value={unitPrice} onChange={(event) => setUnitPrice(event.target.value)} />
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
        <div className="wide">
          <label htmlFor={`${id}-note`}>{entryType === "ADJUSTMENT" ? "사유" : "메모 (선택)"}</label>
          <input id={`${id}-note`} value={note} maxLength={200} onChange={(event) => setNote(event.target.value)} />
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
        {editing ? (
          <button type="button" className="secondary" onClick={onCancel}>
            취소
          </button>
        ) : (
          <button type="button" className="secondary" disabled={preview.isPending || missingInstrument} onClick={() => preview.mutate()}>
            결과 미리보기
          </button>
        )}
        <button type="submit" disabled={save.isPending || missingInstrument}>
          {save.isPending ? "저장 중…" : editing ? "정정 저장" : "저장"}
        </button>
      </div>
    </form>
  );
}
