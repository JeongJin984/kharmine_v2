import type { AssetItem, AssetSummary } from "../../api/ledger";
import { CALCULATION_LABEL, FRESHNESS_LABEL, formatDateTime, formatDecimal, formatKrw } from "../../shared/format";

/** 자산 한 줄의 이름: 종목이면 "이름 (코드)", 현금이면 "현금 (통화)". */
export function assetName(item: Pick<AssetItem, "kind" | "instrumentName" | "symbol" | "currency">): string {
  return item.kind === "CASH" ? `현금 (${item.currency})` : `${item.instrumentName ?? ""} (${item.symbol ?? ""})`;
}

/** 배정: 전량이면 포트폴리오 이름만, 나눴으면 몫과 남은 미배정 수량까지. */
export function allocationText(item: Pick<AssetItem, "allocations" | "allocationStatus" | "unallocatedQuantity">): string {
  if (item.allocations.length === 0) {
    return "미배정";
  }
  const parts = item.allocations.map((allocation) =>
    allocation.quantity === null ? allocation.portfolioName : `${allocation.portfolioName} ${formatDecimal(allocation.quantity)}`);
  if (item.allocationStatus === "PARTIAL") {
    parts.push(`미배정 ${formatDecimal(item.unallocatedQuantity)}`);
  }
  return parts.join(", ");
}

/** 평가 요약. 총액이 없으면 0이 아니라 "계산 불가"와 아는 금액만 보여 준다(INV-06·07). */
export function SummaryLine({ label, summary }: { label: string; summary: AssetSummary }) {
  return (
    <p className="summary-line">
      <strong>{label}</strong>{" "}
      {summary.totalValueKrw !== null ? (
        formatKrw(summary.totalValueKrw)
      ) : (
        <>
          계산 불가 <span className="muted">(확인된 금액 {formatKrw(summary.knownValueKrw)})</span>
        </>
      )}
      <span className="muted">
        {" "}
        · {CALCULATION_LABEL[summary.calculationStatus]} · 시세 {FRESHNESS_LABEL[summary.freshness]}
      </span>
    </p>
  );
}

export function AssetTable({ items, showAccount }: { items: AssetItem[]; showAccount: boolean }) {
  if (items.length === 0) {
    return <p className="empty">보유 자산이 없습니다. 계좌에서 거래를 입력하면 여기에 나타납니다.</p>;
  }
  return (
    <div className="table-scroll">
      <table>
        <thead>
          <tr>
            {showAccount && <th scope="col">계좌</th>}
            <th scope="col">자산</th>
            <th scope="col" className="num">
              수량
            </th>
            <th scope="col" className="num">
              가격
            </th>
            <th scope="col">가격 기준시각</th>
            <th scope="col" className="num">
              평가금액(KRW)
            </th>
            <th scope="col">상태</th>
            <th scope="col">배정</th>
            <th scope="col">마지막 입력일</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <tr key={item.assetSlotId}>
              {showAccount && <td>{item.accountName}</td>}
              <td>{assetName(item)}</td>
              <td className="num">{formatDecimal(item.quantity)}</td>
              <td className="num">
                {item.kind === "CASH" ? "–" : item.price === null ? "–" : `${formatDecimal(item.price)} ${item.currency}`}
              </td>
              <td>{formatDateTime(item.priceAsOf)}</td>
              <td className="num"><strong>{formatKrw(item.valueKrw)}</strong></td>
              <td>
                {CALCULATION_LABEL[item.calculationStatus]}
                {item.kind === "SECURITY" && ` · ${FRESHNESS_LABEL[item.freshness]}`}
                {item.priceSource === "MOCK" && " · 데모"}
              </td>
              <td>{allocationText(item)}</td>
              <td>{item.lastEntryDate ?? "–"}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
