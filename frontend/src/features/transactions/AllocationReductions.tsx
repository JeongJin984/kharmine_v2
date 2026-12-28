import type { AllocationImpact } from "../../api/ledger";
import { formatDecimal } from "../../shared/format";

/** 서버가 준 숫자 글자가 0인지. 금액 계산은 하지 않는다. */
export function isZero(value: string): boolean {
  return !/[1-9]/.test(value);
}

/** 나눠 배정한 자산이 줄 때 어느 포트폴리오에서 줄일지 고른다 (SPEC 7장, AT-88). 부족한 수량은 서버가 계산한다. */
export function AllocationReductions({ impact, assetLabel, values, onChange }: {
  impact: AllocationImpact; assetLabel: string; values: Record<string, string>; onChange: (allocationId: string, value: string) => void }) {
  const unit = impact.kind === "CASH" ? "금액" : "수량";
  return (
    <fieldset className="card">
      <legend>{assetLabel}: 어느 포트폴리오에서 줄일까요?</legend>
      <p className="hint">
        이 거래로 {formatDecimal(impact.decrease)}만큼 줄어듭니다. 입력하지 않은 {unit}은 미배정 {formatDecimal(impact.unallocatedQuantity)}에서 빠집니다.
      </p>
      <div className="form-grid">
        {impact.allocations.map((allocation) => (
          <div key={allocation.allocationId}>
            <label htmlFor={`reduce-${allocation.allocationId}`}>
              {allocation.portfolioName} (배정 {formatDecimal(allocation.quantity)})
            </label>
            <input
              id={`reduce-${allocation.allocationId}`}
              inputMode="decimal"
              placeholder="0"
              value={values[allocation.allocationId] ?? ""}
              onChange={(event) => onChange(allocation.allocationId, event.target.value)}
            />
          </div>
        ))}
      </div>
      {!isZero(impact.remainingReduction) && (
        <p className="form-error" role="alert">
          {formatDecimal(impact.remainingReduction)}만큼 더 골라야 저장할 수 있습니다.
        </p>
      )}
    </fieldset>
  );
}
