import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import {
  type Broker,
  type ImportDraft,
  type ImportPreview,
  type UnsupportedReason,
  previewImport,
  saveImport,
} from "../../api/accountImports";
import { idempotencyKey } from "../../api/ledger";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { useMe } from "../auth/useMe";

const REASON: Record<UnsupportedReason, string> = {
  CREDIT: "신용·대출 잔고",
  NOT_A_STOCK: "주식·ETF가 아님",
  UNKNOWN_INSTRUMENT: "지원하지 않는 종목",
  FRACTIONAL_QUANTITY: "소수 수량을 기록할 수 없는 종목",
};

/** S21 실물 계좌 연동 버튼과 모달(ADR 0020 계좌 불러오기). 안내는 모달에만 둔다. 닫으면 입력한 키와 불러온 내용이 화면에서 사라진다. */
export function AccountImportButton() {
  const me = useMe();
  const [open, setOpen] = useState(false);
  // 이 환경에서 꺼져 있으면 버튼을 그리지 않는다. 눌러서 증권사 키를 넣고 보낸 뒤에야 안 된다는 것을 알게 되면,
  // 쓰지도 않을 키가 이미 서버로 간 뒤다. 켜져 있는지는 서버가 알려 준다(/me).
  if (me.data?.accountImportEnabled !== true) {
    return null;
  }
  return (
    <>
      <button type="button" className="secondary" onClick={() => setOpen(true)}>
        실물 계좌 연동하기
      </button>
      {open && <AccountImportDialog onClose={() => setOpen(false)} />}
    </>
  );
}

function AccountImportDialog({ onClose }: { onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [preview, setPreview] = useState<ImportPreview | null>(null);
  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);
  return (
    <dialog ref={dialog} className="account-import" aria-labelledby="import-title" onCancel={onClose}>
      <h2 id="import-title">{preview === null ? "실물 계좌 연동하기" : "예상 포트폴리오 구성"}</h2>
      {preview === null ? (
        <KeyForm onLoaded={setPreview} onClose={onClose} />
      ) : (
        <PreviewStep preview={preview} onClose={onClose} />
      )}
    </dialog>
  );
}

function KeyForm({ onLoaded, onClose }: { onLoaded: (preview: ImportPreview) => void; onClose: () => void }) {
  const [broker, setBroker] = useState<Broker>("LS_SEC");
  const [appKey, setAppKey] = useState("");
  const [appSecret, setAppSecret] = useState("");
  // 키는 이 컴포넌트의 상태에만 있다. 변수로 넘기면 mutation 캐시에 남으므로 넘기지 않는다.
  const load = useMutation({
    mutationFn: () => previewImport(broker, appKey, appSecret),
    gcTime: 0,
    onSuccess: onLoaded,
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    load.mutate();
  };
  if (load.isPending) {
    return (
      <div className="import-loading">
        <span className="spinner" aria-hidden="true" />
        <p role="status"><strong>불러오는 중…</strong></p>
        <p className="hint">LS증권에서 보유 종목과 현금을 읽고 있습니다.</p>
        <button type="button" className="secondary" onClick={onClose}>취소</button>
      </div>
    );
  }
  return (
    <form onSubmit={submit} autoComplete="off">
      <p>
        증권사 계좌의 보유 종목과 현금을 한 번 읽어 와 새 계좌 하나와, 그 계좌를 통째로 담은 포트폴리오 하나로 저장합니다.
      </p>
      <p className="muted">자동으로 갱신되지는 않습니다. 주문은 하지 않습니다.</p>
      <label htmlFor="import-broker">증권사</label>
      <select id="import-broker" value={broker} onChange={(event) => setBroker(event.target.value as Broker)}>
        <option value="LS_SEC">LS증권</option>
      </select>
      {/* type=password면 브라우저가 키를 저장하겠냐고 묻는다. 글자만 가린다. */}
      <label htmlFor="import-key">앱키 (App Key)</label>
      <input
        id="import-key" className="masked" value={appKey} onChange={(event) => setAppKey(event.target.value)}
        autoComplete="off" autoCapitalize="off" spellCheck={false} maxLength={200} required
      />
      <label htmlFor="import-secret">시크릿키 (App Secret Key)</label>
      <input
        id="import-secret" className="masked" value={appSecret} onChange={(event) => setAppSecret(event.target.value)}
        autoComplete="off" autoCapitalize="off" spellCheck={false} maxLength={200} required
      />
      <p className="hint">
        키는 저장하지 않습니다. 이번 조회에만 쓰고 바로 버리므로, 다시 불러오려면 다시 입력해야 합니다. 증권사 비밀번호는 묻지 않습니다.
      </p>
      {load.isError && <p className="form-error" role="alert">{errorMessage(load.error)}</p>}
      <div className="actions">
        <button type="submit" disabled={appKey.trim() === "" || appSecret.trim() === ""}>
          불러오기
        </button>
        <button type="button" className="secondary" onClick={onClose}>취소</button>
      </div>
    </form>
  );
}

interface Row {
  id: string;
  label: string;
  currency: string;
  /** 있으면 종목, 없으면 현금. */
  instrumentId: string | null;
  isCash: boolean;
  amount: string;
  cost: string;
  included: boolean;
  /** 있으면 저장할 수 없는 자산이라 고칠 수 없다. */
  blocked: string | null;
}

function toRows(preview: ImportPreview): Row[] {
  return [
    ...preview.holdings.map((holding, index) => ({
      id: `${holding.symbol}-${index}`,
      label: `${holding.name} (${holding.symbol})`,
      currency: holding.currency,
      instrumentId: holding.instrumentId,
      isCash: false,
      amount: formatDecimal(holding.quantity),
      cost: holding.averageCost === null ? "" : formatDecimal(holding.averageCost),
      included: holding.instrumentId !== null,
      blocked: holding.unsupportedReason === null ? null : REASON[holding.unsupportedReason],
    })),
    ...preview.cash.map((item) => ({
      id: `cash-${item.currency}`,
      label: `현금 (${item.currency})`,
      currency: item.currency,
      instrumentId: null,
      isCash: true,
      amount: formatDecimal(item.amount),
      cost: "",
      included: !item.amount.startsWith("-"),
      blocked: item.amount.startsWith("-") ? "마이너스 현금" : null,
    })),
  ];
}

const plain = (value: string) => value.replaceAll(",", "").trim();
const isDecimal = (value: string) => /^\d+(\.\d{1,10})?$/.test(plain(value));
const isPositive = (value: string) => isDecimal(value) && /[1-9]/.test(value);
const isCost = (value: string) => plain(value) === "" || isDecimal(value);

function toDraft(preview: ImportPreview, name: string, rows: Row[]): ImportDraft {
  return {
    broker: preview.broker,
    name: name.trim(),
    holdings: rows.flatMap((row) =>
      row.instrumentId === null
        ? []
        : [{ instrumentId: row.instrumentId, quantity: plain(row.amount), averageCost: plain(row.cost) || undefined }]),
    cash: rows.filter((row) => row.isCash).map((row) => ({ currency: row.currency, amount: plain(row.amount) })),
  };
}

function PreviewStep({ preview, onClose }: { preview: ImportPreview; onClose: () => void }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [name, setName] = useState("LS증권 계좌");
  const [rows, setRows] = useState(() => toRows(preview));
  const request = useRef({ body: "", key: "" });
  const included = rows.filter((row) => row.included);
  const excluded = rows.length - included.length;
  const valid = included.every((row) => isPositive(row.amount) && isCost(row.cost));
  const save = useMutation({
    mutationFn: () => {
      const draft = toDraft(preview, name, included);
      const body = JSON.stringify(draft);
      // 같은 구성을 다시 보내면 같은 멱등키, 고친 구성이면 새 멱등키.
      if (request.current.body !== body) {
        request.current = { body, key: idempotencyKey() };
      }
      return saveImport(draft, request.current.key);
    },
    gcTime: 0,
    onSuccess: async ({ portfolioId }) => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY }),
        queryClient.invalidateQueries({ queryKey: ["accounts"] }),
      ]);
      onClose();
      await navigate(`/portfolios/${portfolioId}`);
    },
  });
  const change = (id: string, patch: Partial<Row>) =>
    setRows((current) => current.map((row) => (row.id === id ? { ...row, ...patch } : row)));
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };
  return (
    <form onSubmit={submit} autoComplete="off">
      <p>
        불러온 내용입니다. 수량·평균 단가·현금을 고치거나 뺄 자산의 체크를 풀 수 있습니다. <strong>아직 저장하지 않았습니다.</strong>
      </p>
      {!preview.overseasRead && (
        <p className="form-info" role="status">해외 잔고는 읽지 못했습니다. 해외 주식이 있다면 저장한 뒤 직접 입력해 주세요.</p>
      )}
      {rows.length === 0 ? (
        <p className="empty">이 계좌에 보유 종목이나 현금이 없습니다.</p>
      ) : (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">포함</th>
                <th scope="col">자산</th>
                <th scope="col">수량·금액</th>
                <th scope="col">평균 단가</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={row.id} className={row.included ? undefined : "excluded"}>
                  <td>
                    <input
                      type="checkbox" aria-label={`${row.label} 포함`} checked={row.included} disabled={row.blocked !== null}
                      onChange={(event) => change(row.id, { included: event.target.checked })}
                    />
                  </td>
                  <td>
                    {row.label}
                    {row.blocked !== null && <span className="hint"> 제외: {row.blocked}</span>}
                  </td>
                  <td>
                    {row.blocked !== null ? row.amount : (
                      <input
                        aria-label={`${row.label} ${row.isCash ? "금액" : "수량"}`} inputMode="decimal" value={row.amount}
                        disabled={!row.included} aria-invalid={row.included && !isPositive(row.amount)}
                        onChange={(event) => change(row.id, { amount: event.target.value })}
                      />
                    )}
                  </td>
                  <td>
                    {row.isCash || row.blocked !== null ? "–" : (
                      <span className="with-unit">
                        <input
                          aria-label={`${row.label} 평균 단가`} inputMode="decimal" value={row.cost} placeholder="모름"
                          disabled={!row.included} aria-invalid={row.included && !isCost(row.cost)}
                          onChange={(event) => change(row.id, { cost: event.target.value })}
                        />
                        {row.currency}
                      </span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {!valid && <p className="form-error" role="alert">수량과 금액은 0보다 큰 숫자, 평균 단가는 숫자나 빈칸이어야 합니다.</p>}
      {excluded > 0 && <p className="hint">제외 {excluded}개는 저장되지 않아 포트폴리오 비중 계산에서도 빠집니다.</p>}
      <label htmlFor="import-name">계좌·포트폴리오 이름 (1~40자)</label>
      <input id="import-name" value={name} maxLength={40} required onChange={(event) => setName(event.target.value)} />
      <p className="hint">
        저장하면 새 계좌 하나와, 그 계좌 전체를 담은 포트폴리오 하나가 만들어집니다. 전에 저장한 계좌를 다시 불러와 저장하면 자산이 두 번 잡힙니다.
      </p>
      {save.isError && <p className="form-error" role="alert">{errorMessage(save.error)}</p>}
      <div className="actions">
        <button type="submit" disabled={save.isPending || included.length === 0 || !valid || name.trim() === ""}>
          {save.isPending ? "저장하는 중…" : "저장"}
        </button>
        <button type="button" className="secondary" onClick={onClose}>저장하지 않고 닫기</button>
      </div>
    </form>
  );
}
