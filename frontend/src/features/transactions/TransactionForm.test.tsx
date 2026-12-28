import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import type { Transaction } from "../../api/ledger";
import { type RecordedCall, json, ok, stubApi } from "../../test/fakeApi";
import { TransactionForm } from "./TransactionForm";

const INSTRUMENT = { id: "i-x", market: "XKRX", symbol: "KHX", name: "가상종목 X", currency: "KRW", assetType: "STOCK", fractionalAllowed: false };
const QUOTE = { instrumentId: "i-x", currency: "KRW", price: "50000.0000000000", priceAsOf: "2026-12-28T01:00:00Z", freshness: "FRESH", priceSource: "LIVE" };
const PREVIEW = { resultingQuantity: "10", resultingCash: "500000", cashCurrency: "KRW", tradeAmount: "500000.0000000000", cashShortfall: null as string | null };

function show({ quote = QUOTE as object, preview = PREVIEW, save = () => ok({}, 201), editing }: {
  quote?: object; preview?: typeof PREVIEW; save?: () => Response; editing?: Transaction } = {}) {
  const api = stubApi((call: RecordedCall) => {
    if (call.path.startsWith("/instruments?")) return ok({ items: [INSTRUMENT], nextCursor: null });
    if (call.path === "/market-data/refreshes") return ok({ refreshId: "r", status: "DONE", targetCount: 1, updatedCount: 1, failedCount: 0, skippedCount: 0 }, 202);
    if (call.path === "/instruments/i-x/quote") return ok(quote);
    if (call.path === "/transactions/previews") return ok(preview);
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
    expect(await screen.findByText(/현금이 300,000 KRW 부족해/)).toBeInTheDocument();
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
