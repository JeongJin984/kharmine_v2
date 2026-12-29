import type { AssetItem, AssetSummary } from "../../api/ledger";
import { KindBadge } from "../../shared/AccountKind";
import { ReturnRate } from "../../shared/Drift";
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

/** "USD" → "미국 달러". */
export function currencyName(currency: string): string {
  return new Intl.DisplayNames("ko", { type: "currency" }).of(currency) ?? currency;
}

/** 종목과 통화(현금)가 섞인 표에서 묶음이 바뀌는 자리의 제목 줄. 종목이 먼저 오게 정렬해 넘긴다. */
export function KindRow({ items, index, columns }: { items: { kind: "SECURITY" | "CASH" }[]; index: number; columns: number }) {
  return index > 0 && items[index - 1]?.kind === items[index]?.kind ? null : (
    <tr className="kind-row">
      <th scope="colgroup" colSpan={columns}>{items[index]?.kind === "CASH" ? "통화 (현금)" : "종목"}</th>
    </tr>
  );
}

export function securitiesFirst<T extends { kind: "SECURITY" | "CASH" }>(items: T[]): T[] {
  return [...items.filter((item) => item.kind === "SECURITY"), ...items.filter((item) => item.kind === "CASH")];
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

/** 종목과 통화(현금)를 나눠 보여 준다. */
export function AssetTable({ items, showAccount }: { items: AssetItem[]; showAccount: boolean }) {
  if (items.length === 0) {
    return <p className="empty">보유 자산이 없습니다. 계좌에서 거래를 입력하면 여기에 나타납니다.</p>;
  }
  const securities = items.filter((item) => item.kind === "SECURITY");
  const cash = items.filter((item) => item.kind === "CASH").sort((a, b) => a.currency.localeCompare(b.currency));
  return (
    <>
      {securities.length > 0 && cash.length > 0 && <h3>종목</h3>}
      {securities.length > 0 && (
        <>
          <SecurityTable items={securities} showAccount={showAccount} />
          <p className="hint">
            평단가는 지금 가진 수량의 평균이고, 수익률은 그 단가 대비입니다. 환율 변동, 수수료·세금·배당, 이미 판 손익은 넣지 않습니다.
            포트폴리오에 담은 단가와는 다를 수 있습니다.
          </p>
        </>
      )}
      {securities.length > 0 && cash.length > 0 && <h3>통화 (현금)</h3>}
      {cash.length > 0 && <CashTable items={cash} showAccount={showAccount} />}
    </>
  );
}

function CashTable({ items, showAccount }: { items: AssetItem[]; showAccount: boolean }) {
  return (
    <div className="table-scroll">
      <table>
        <thead>
          <tr>
            {showAccount && <th scope="col">계좌</th>}
            <th scope="col">구분</th>
            <th scope="col">자산</th>
            <th scope="col">통화</th>
            <th scope="col" className="num">금액</th>
            <th scope="col" className="num">환율</th>
            <th scope="col" className="num">평가금액(KRW)</th>
            <th scope="col">상태</th>
            <th scope="col">배정</th>
            <th scope="col">마지막 입력일</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <tr key={item.assetSlotId}>
              {showAccount && <td>{item.accountName}</td>}
              <td><KindBadge kind={item.accountKind} /></td>
              <td>{assetName(item)}</td>
              <td>{currencyName(item.currency)}</td>
              <td className="num">{formatDecimal(item.quantity)}</td>
              <td className="num">{item.fxRate === null ? "–" : formatDecimal(item.fxRate)}</td>
              <td className="num"><strong>{formatKrw(item.valueKrw)}</strong></td>
              <td>
                {CALCULATION_LABEL[item.calculationStatus]}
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

function SecurityTable({ items, showAccount }: { items: AssetItem[]; showAccount: boolean }) {
  return (
    <div className="table-scroll">
      <table>
        <thead>
          <tr>
            {showAccount && <th scope="col">계좌</th>}
            <th scope="col">구분</th>
            <th scope="col">자산</th>
            <th scope="col" className="num">
              수량
            </th>
            <th scope="col" className="num">
              평단가
            </th>
            <th scope="col" className="num">
              가격
            </th>
            <th scope="col" className="num">
              수익률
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
              <td><KindBadge kind={item.accountKind} /></td>
              <td>{assetName(item)}</td>
              <td className="num">{formatDecimal(item.quantity)}</td>
              <td className="num">{item.averageCost === null ? "–" : `${formatDecimal(item.averageCost, 2)} ${item.currency}`}</td>
              <td className="num">
                {item.price === null ? "–" : `${formatDecimal(item.price)} ${item.currency}`}
              </td>
              <td className="num">
                <ReturnRate value={item.returnPct} />
              </td>
              <td>{formatDateTime(item.priceAsOf)}</td>
              <td className="num"><strong>{formatKrw(item.valueKrw)}</strong></td>
              <td>
                {CALCULATION_LABEL[item.calculationStatus]}
                {` · ${FRESHNESS_LABEL[item.freshness]}`}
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
