import { render, screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { AssetItem } from "../../api/ledger";
import { AssetTable } from "./AssetTable";

function item(over: Partial<AssetItem>): AssetItem {
  return {
    assetSlotId: "s-1", accountId: "a-1", accountName: "계좌1", accountKind: "VIRTUAL", institutionLabel: null, kind: "SECURITY", instrumentId: "i-1",
    symbol: "KHX", instrumentName: "가상종목 X", market: "XKRX", currency: "KRW", quantity: "10", averageCost: "41666.6666666667",
    returnPct: "20.000000", price: "50000", priceAsOf: "2026-12-28T00:00:00Z", fxRate: null, valueKrw: "500000",
    calculationStatus: "COMPLETE", freshness: "FRESH", priceSource: "MOCK", lastEntryDate: "2026-12-28",
    allocationStatus: "UNALLOCATED", unallocatedQuantity: "10", allocations: [], ...over,
  };
}

describe("자산 표 (S04·S14)", () => {
  it("실물과 가상을 구분해 보여 준다 (AT-96)", () => {
    render(<AssetTable showAccount items={[
      item({ instrumentName: "가 종목", accountKind: "REAL" }),
      item({ assetSlotId: "s-2", instrumentName: "나 종목" }),
      item({ assetSlotId: "s-3", kind: "CASH", currency: "USD", accountKind: "REAL" }),
    ]} />);
    expect(within(screen.getByRole("row", { name: /가 종목/ })).getByText("실물")).toBeInTheDocument();
    expect(within(screen.getByRole("row", { name: /나 종목/ })).getByText("가상")).toBeInTheDocument();
    expect(within(screen.getByRole("row", { name: /미국 달러/ })).getByText("실물")).toBeInTheDocument();
  });

  it("종목의 평단가와 수익률을 보여 주고, 모르면 비우고, 현금에는 없다 (AT-94)", () => {
    render(<AssetTable showAccount items={[
      item({}),
      item({ assetSlotId: "s-2", instrumentName: "가상종목 Y", averageCost: null, returnPct: null }),
      item({ assetSlotId: "s-3", kind: "CASH", instrumentId: null, instrumentName: null, symbol: null, averageCost: null, returnPct: null, price: null }),
    ]} />);
    const x = within(screen.getByRole("row", { name: /가상종목 X/ }));
    expect(x.getByText("41,666.67 KRW")).toBeInTheDocument();
    expect(x.getByText("+20%")).toHaveClass("up");
    expect(within(screen.getByRole("row", { name: /가상종목 Y/ })).getAllByText("–")).toHaveLength(2);
    expect(screen.getAllByRole("columnheader", { name: "평단가" })).toHaveLength(1);
  });
});
