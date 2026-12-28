import type { TransactionPreview } from "../../api/ledger";
import { formatDateTime, formatDecimal, formatKrw } from "../../shared/format";

/** 외화 현금이 필요할 때 환율과 원화 금액. 둘 다 서버가 준 값이다. 원화면 아무것도 보이지 않는다. */
export function FxNote({ preview, currency }: { preview: TransactionPreview; currency: string }) {
  if (currency === "KRW") {
    return null;
  }
  if (preview.fxRate === null) {
    return <p className="hint">{currency} 환율을 아직 받지 못했습니다.</p>;
  }
  return (
    <p className="hint">
      환율 1 {currency} = {formatDecimal(preview.fxRate)} KRW ({formatDateTime(preview.fxRateAsOf)} 기준)
      {preview.cashNeededKrw !== null && ` · 약 ${formatKrw(preview.cashNeededKrw)}`}
    </p>
  );
}
