import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import type { AllocationImpact, Transaction } from "../../api/ledger";
import { type RecordedCall, json, ok, stubApi } from "../../test/fakeApi";
import { TransactionForm } from "./TransactionForm";

const INSTRUMENT = { id: "i-x", market: "XKRX", symbol: "KHX", name: "가상종목 X", currency: "KRW", assetType: "STOCK", fractionalAllowed: false };
const QUOTE = { instrumentId: "i-x", currency: "KRW", price: "50000.0000000000", priceAsOf: "2026-12-28T01:00:00Z", freshness: "FRESH", priceSource: "LIVE" };
const PREVIEW = { resultingQuantity: "10", resultingCash: "500000", cashCurrency: "KRW", tradeAmount: "500000.0000000000", cashShortfall: null as string | null, cashNeededKrw: null as string | null, fxRate: null as string | null, fxRateAsOf: null as string | null, allocationImpacts: [] as AllocationImpact[] };

function show({ quote = QUOTE as object, preview = PREVIEW, save = () => ok({}, 201), editing, portfolios = [] }: {
  portfolios?: object[];
  quote?: object; preview?: typeof PREVIEW | ((call: RecordedCall) => typeof PREVIEW); save?: () => Response; editing?: Transaction } = {}) {
  const api = stubApi((call: RecordedCall) => {
    if (call.path.startsWith("/instruments?")) return ok({ items: [INSTRUMENT], nextCursor: null });
    if (call.path === "/market-data/refreshes") return ok({ refreshId: "r", status: "DONE", targetCount: 1, updatedCount: 1, failedCount: 0, skippedCount: 0 }, 202);
    if (call.path === "/instruments/i-x/quote") return ok(quote);
    if (call.path.startsWith("/accounts")) return ok({ items: [{ id: "a-1", name: "내 계좌", kind: "VIRTUAL" }], nextCursor: null });
    if (call.path === "/portfolios") return ok({ items: portfolios, nextCursor: null });
    if (call.path === "/transactions/previews") return ok(typeof preview === "function" ? preview(call) : preview);
    if (call.path.startsWith("/transactions")) return save();
    return undefined;
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter><TransactionForm accountId="a-1" onSaved={() => undefined} editing={editing} /></MemoryRouter>
    </QueryClientProvider>,
  );
  return api;
}

async function pick() {
  fireEvent.change(screen.getByLabelText(/종목/), { target: { value: "KHX" } });
  fireEvent.click(await screen.findByRole("button", { name: /가상종목 X/ }));
}

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("담을 포트폴리오 (AT-96)", () => {
  it("계좌와 구분이 같거나 비어 있는 포트폴리오만 고를 수 있다", async () => {
    show({ portfolios: [
      { portfolioId: "p-r", name: "증권사 것", status: "ACTIVE", kind: "REAL" },
      { portfolioId: "p-v", name: "연습", status: "ACTIVE", kind: "VIRTUAL" },
      { portfolioId: "p-0", name: "빈 것", status: "DRAFT", kind: null },
    ] });
    expect(await screen.findByRole("option", { name: "연습 (가상)" })).toBeInTheDocument();
    expect(screen.getByRole("option", { name: "빈 것" })).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole("option", { name: /증권사 것/ })).toBeNull());
  });
});

describe("현재가로 단가 채우기", () => {
  it("오늘 매수면 현재가를 채우고, 수량을 넣으면 서버가 계산한 거래 대금을 보인다", async () => {
    const { calls } = show();
    await pick();
    await waitFor(() => expect(screen.getByLabelText("단가")).toHaveValue("50000"));
    expect(calls.find((call) => call.path === "/market-data/refreshes")?.body).toEqual({ scope: "INSTRUMENT", trigger: "PAGE_OPEN", targetId: "i-x" });
    fireEvent.change(screen.getByLabelText("수량"), { target: { value: "10" } });
    expect(await screen.findByText("500,000 KRW")).toBeInTheDocument();
    expect(calls.find((call) => call.path === "/transactions/previews")?.body).toMatchObject({ quantity: "10", unitPrice: "50000" });
  });

  it("직접 넣은 단가는 덮어쓰지 않고, 버튼을 누르면 현재가로 바꾼다", async () => {
    show();
    fireEvent.change(screen.getByLabelText("단가"), { target: { value: "48000" } });
    await pick();
    const fill = await screen.findByRole("button", { name: "현재가로 채우기" });
    expect(screen.getByLabelText("단가")).toHaveValue("48000");
    fireEvent.click(fill);
    expect(screen.getByLabelText("단가")).toHaveValue("50000");
  });

  it("지난 날짜와 오래된 시세는 자동으로 채우지 않는다", async () => {
    show();
    fireEvent.change(screen.getByLabelText("날짜"), { target: { value: "2026-01-05" } });
    await pick();
    await screen.findByRole("button", { name: "현재가로 채우기" });
    expect(screen.getByLabelText("단가")).toHaveValue("");
  });

  it("가격을 받지 못하면 직접 입력하라고 알린다", async () => {
    show({ quote: { ...QUOTE, price: null, priceAsOf: null, freshness: "MISSING", priceSource: null } });
    await pick();
    expect(await screen.findByText(/현재가를 받지 못했습니다/)).toBeInTheDocument();
    expect(screen.getByLabelText("단가")).toHaveValue("");
  });
});

describe("현금 부족 (AT-85)", () => {
  it("부족한 금액을 알리고, 입금과 함께 또는 현금 반영 없이 저장한다", async () => {
    const { calls } = show({ preview: { ...PREVIEW, resultingCash: "-300000", cashShortfall: "300000.0000000000" } });
    await pick();
    fireEvent.change(screen.getByLabelText("수량"), { target: { value: "10" } });
    expect(await screen.findByText(/현금이 300,000 KRW 부족합니다. 입금하시겠습니까/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }));
    const saves = () => calls.filter((call) => call.path === "/transactions");
    await waitFor(() => expect(saves()).toHaveLength(1));
    expect(saves()[0]?.body).toMatchObject({ entryType: "BUY", quantity: "10", unitPrice: "50000", depositShortfall: true });

    await screen.findByText("저장했습니다.");
    fireEvent.change(screen.getByLabelText("수량"), { target: { value: "10" } });
    fireEvent.click(await screen.findByRole("button", { name: "현금 반영 없이 저장" }));
    await waitFor(() => expect(saves()).toHaveLength(2));
    expect(saves()[1]?.body).toMatchObject({ affectsCash: false });
    expect(saves()[1]?.body).not.toHaveProperty("depositShortfall");
  });

  it("출금이 거부되면 이유만 알린다", async () => {
    show({ save: () => json(422, { error: { code: "NEGATIVE_CASH", message: "현금이 부족해 저장할 수 없습니다.", details: { shortfall: "1.0000000000", currency: "KRW" } }, meta: { requestId: "t" } }) });
    fireEvent.change(screen.getByLabelText("유형"), { target: { value: "CASH_OUT" } });
    fireEvent.change(screen.getByLabelText("금액"), { target: { value: "5" } });
    fireEvent.click(screen.getByRole("button", { name: "저장" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("현금이 1 KRW 부족해");
    expect(screen.queryByRole("button", { name: /입금으로 기록하고/ })).not.toBeInTheDocument();
  });
});

describe("나눠 배정한 자산 줄이기 (AT-88)", () => {
  const impact = (remainingReduction: string): AllocationImpact => ({
    assetSlotId: "s-1", kind: "SECURITY", unallocatedQuantity: "10", decrease: "40", remainingReduction,
    allocations: [
      { allocationId: "al-a", portfolioId: "p-a", portfolioName: "장기", quantity: "60" },
      { allocationId: "al-b", portfolioId: "p-b", portfolioName: "단기", quantity: "30" },
    ],
  });

  it("매도하면 어느 포트폴리오에서 줄일지 고르고, 고른 수량을 함께 저장한다", async () => {
    const { calls } = show({
      preview: (call) => ({ ...PREVIEW, allocationImpacts: [impact((call.body as { allocationReductions?: unknown }).allocationReductions ? "0.0000000000" : "30")] }),
    });
    fireEvent.change(screen.getByLabelText("유형"), { target: { value: "SELL" } });
    await pick();
    fireEvent.change(screen.getByLabelText("수량"), { target: { value: "40" } });
    expect(await screen.findByText("30만큼 더 골라야 저장할 수 있습니다.")).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("장기 (배정 60)"), { target: { value: "30" } });
    await waitFor(() => expect(screen.queryByText(/더 골라야/)).not.toBeInTheDocument());
    expect(screen.getByLabelText("장기 (배정 60)")).toHaveValue("30");
    fireEvent.click(screen.getByRole("button", { name: "저장" }));
    await waitFor(() => expect(calls.find((call) => call.path === "/transactions")?.body).toMatchObject({
      entryType: "SELL", quantity: "40", allocationReductions: [{ allocationId: "al-a", quantity: "30" }],
    }));
  });

  it("출금도 배정한 현금을 넘으면 고르게 한다", async () => {
    show({ preview: { ...PREVIEW, allocationImpacts: [{ ...impact("5"), kind: "CASH" }] } });
    fireEvent.change(screen.getByLabelText("유형"), { target: { value: "CASH_OUT" } });
    fireEvent.change(screen.getByLabelText("금액"), { target: { value: "40" } });
    expect(await screen.findByText("현금 (KRW): 어느 포트폴리오에서 줄일까요?")).toBeInTheDocument();
  });
});
