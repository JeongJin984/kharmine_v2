import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import {
  type Broker,
  type ImportPreview,
  type UnsupportedReason,
  importable,
  previewImport,
  saveImport,
} from "../../api/accountImports";
import { idempotencyKey } from "../../api/ledger";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";

const REASON: Record<UnsupportedReason, string> = {
  CREDIT: "신용·대출 잔고",
  NOT_A_STOCK: "주식·ETF가 아님",
  UNKNOWN_INSTRUMENT: "지원하지 않는 종목",
  FRACTIONAL_QUANTITY: "소수 수량을 기록할 수 없는 종목",
};

/** S21 계좌 불러오기 버튼과 모달. 닫으면 입력한 키와 불러온 내용이 화면에서 사라진다. */
export function AccountImportButton() {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button type="button" className="secondary" onClick={() => setOpen(true)}>
        계좌 불러오기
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
      <h2 id="import-title">계좌 불러오기</h2>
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
  return (
    <form onSubmit={submit} autoComplete="off">
      <p className="muted">증권사 계좌의 보유 종목과 현금을 한 번 읽어 옵니다. 주문은 하지 않습니다.</p>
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
        <button type="submit" disabled={load.isPending || appKey.trim() === "" || appSecret.trim() === ""}>
          {load.isPending ? "불러오는 중…" : "불러오기"}
        </button>
        <button type="button" className="secondary" onClick={onClose}>취소</button>
      </div>
    </form>
  );
}

function PreviewStep({ preview, onClose }: { preview: ImportPreview; onClose: () => void }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [name, setName] = useState("LS증권 계좌");
  const [requestKey] = useState(idempotencyKey);
  const { holdings, cash } = importable(preview);
  const count = holdings.length + cash.length;
  const skipped = preview.holdings.length + preview.cash.length - count;
  const save = useMutation({
    mutationFn: () => saveImport(name, preview, requestKey),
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
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };
  return (
    <form onSubmit={submit}>
      <p>불러왔습니다. <strong>아직 저장하지 않았습니다.</strong></p>
      {!preview.overseasRead && (
        <p className="form-info" role="status">해외 잔고는 읽지 못했습니다. 해외 주식이 있다면 저장한 뒤 직접 입력해 주세요.</p>
      )}
      {preview.holdings.length + preview.cash.length === 0 ? (
        <p className="empty">이 계좌에 보유 종목이나 현금이 없습니다.</p>
      ) : (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">자산</th>
                <th scope="col" className="num">수량·금액</th>
                <th scope="col" className="num">평균 단가</th>
                <th scope="col">저장</th>
              </tr>
            </thead>
            <tbody>
              {preview.holdings.map((holding, index) => (
                <tr key={`${holding.symbol}-${index}`}>
                  <td>{holding.name} ({holding.symbol})</td>
                  <td className="num">{formatDecimal(holding.quantity)}</td>
                  <td className="num">
                    {holding.averageCost === null ? "–" : `${formatDecimal(holding.averageCost, 4)} ${holding.currency}`}
                  </td>
                  <td>{holding.unsupportedReason === null ? "가능" : `제외: ${REASON[holding.unsupportedReason]}`}</td>
                </tr>
              ))}
              {preview.cash.map((item) => (
                <tr key={item.currency}>
                  <td>현금 ({item.currency})</td>
                  <td className="num">{formatDecimal(item.amount)}</td>
                  <td className="num">–</td>
                  <td>{item.amount.startsWith("-") ? "제외: 마이너스 현금" : "가능"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {skipped > 0 && <p className="hint">제외 {skipped}개는 저장되지 않아 포트폴리오 비중 계산에서도 빠집니다.</p>}
      <label htmlFor="import-name">계좌·포트폴리오 이름 (1~40자)</label>
      <input id="import-name" value={name} maxLength={40} required onChange={(event) => setName(event.target.value)} />
      <p className="hint">
        저장하면 새 계좌 하나와, 그 계좌 전체를 담은 포트폴리오 하나가 만들어집니다. 전에 저장한 계좌를 다시 불러와 저장하면 자산이 두 번 잡힙니다.
      </p>
      {save.isError && <p className="form-error" role="alert">{errorMessage(save.error)}</p>}
      <div className="actions">
        <button type="submit" disabled={save.isPending || count === 0 || name.trim() === ""}>
          {save.isPending ? "저장하는 중…" : "저장하고 포트폴리오 만들기"}
        </button>
        <button type="button" className="secondary" onClick={onClose}>저장하지 않고 닫기</button>
      </div>
    </form>
  );
}
