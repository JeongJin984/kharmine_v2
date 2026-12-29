import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import type { AssetItem } from "../../api/ledger";
import type { Allocation } from "../../api/portfolios";
import { type RecordedCall, ok, stubApi } from "../../test/fakeApi";
import { ShareDialog } from "./ShareDialogs";

const slot = (id: string, accountId: string, accountName: string) => ({
  assetSlotId: id, accountId, accountName, accountKind: "VIRTUAL", kind: "SECURITY", instrumentId: "i-x", instrumentName: "가상종목 X",
  symbol: "KHX", currency: "KRW", quantity: "100", allocations: [{ allocationId: `al-${id}`, portfolioId: "p-1", portfolioName: "장기", quantity: "60" }],
}) as unknown as AssetItem;
const FIRST = slot("s-1", "a-1", "첫째");
const SECOND = slot("s-2", "a-2", "둘째");
const ALLOCATIONS = new Map([FIRST, SECOND].map((item) => [item.assetSlotId, {
  allocationId: `al-${item.assetSlotId}`, assetSlotId: item.assetSlotId, quantity: "60", version: 0 } as Allocation]));

/** 몫 60, 미배정 10, 보유 100인 계좌. 답은 서버가 줄 값을 그대로 흉내 낸다. */
const ANSWERS: Record<string, object> = {
  0: { increase: "0", decrease: "60", shortfall: "0" },
  65: { increase: "5", decrease: "0", shortfall: "0" },
  75: { increase: "15", decrease: "0", shortfall: "5" },
  45: { increase: "0", decrease: "15", shortfall: "0" },
};

function show(slots: AssetItem[]) {
  const api = stubApi((call: RecordedCall) => {
    const body = call.body as { quantity: string };
    if (call.path.startsWith("/accounts")) return ok({ items: [
      { id: "a-3", name: "셋째", kind: "VIRTUAL" }, { id: "a-1", name: "첫째", kind: "VIRTUAL" }, { id: "a-2", name: "둘째", kind: "VIRTUAL" },
      { id: "a-9", name: "증권사", kind: "REAL" }], nextCursor: null });
    if (call.path === "/portfolios/p-1/allocations/previews") return ok({
      allocationId: "al-s-1", whole: false, currentQuantity: "60", heldQuantity: "100", unallocatedQuantity: "10", ...ANSWERS[body.quantity] });
    if (call.path.startsWith("/portfolios/p-1/allocations")) return ok({ items: [...ALLOCATIONS.values()], nextCursor: null });
    if (call.path.startsWith("/allocations/")) return body.quantity === "75"
      ? new Response(JSON.stringify({ error: { code: "ALLOCATION_EXCEEDED", message: "모자람", details: { shortfall: "5" } }, meta: { requestId: "t" } }), { status: 422, headers: { "Content-Type": "application/json" } })
      : ok({});
    if (call.path === "/market-data/refreshes") return ok({ refreshId: "r", status: "DONE", targetCount: 1, updatedCount: 1, failedCount: 0, skippedCount: 0 }, 202);
    if (call.path === "/instruments/i-x/quote") return ok({ instrumentId: "i-x", currency: "KRW", price: "50000", priceAsOf: "2026-12-29T00:00:00Z", freshness: "FRESH", priceSource: "LIVE" });
    if (call.path === "/transactions/previews") return ok({
      resultingQuantity: "85", resultingCash: "750000", cashCurrency: "KRW", tradeAmount: "750000", cashShortfall: null, cashNeededKrw: null, fxRate: null, fxRateAsOf: null, allocationImpacts: [] });
    if (call.path === "/transactions") return ok({}, 201);
    return undefined;
  });
  const onSaved = vi.fn();
  const onShortage = vi.fn();
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <ShareDialog
          group={{ key: "SECURITY:i-x", label: "가상종목 X (KHX)", slots }} held={slots} allocations={ALLOCATIONS}
          portfolio={{ id: "p-1", name: "장기", kind: "VIRTUAL" }} onSaved={onSaved} onShortage={onShortage} onClose={vi.fn()}
        />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  const sent = (method: string, path: string) => api.calls.filter((call) => call.method === method && call.path.startsWith(path));
  return { onSaved, onShortage, sent };
}

async function changeTo(quantity: string) {
  const input = await screen.findByLabelText("이 계좌에서 담을 수량");
  await waitFor(() => expect(input).toHaveValue("60"));
  fireEvent.change(input, { target: { value: quantity } });
  fireEvent.click(screen.getByRole("button", { name: "변경" }));
}

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () { this.setAttribute("open", ""); };
  HTMLDialogElement.prototype.close = function () { this.removeAttribute("open"); };
});
afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("수량 변경 (S08, AT-97)", () => {
  it("계좌가 여럿이면 먼저 고르게 하고, 구분이 같은 계좌만 담긴 순서로 보인다", async () => {
    show([FIRST, SECOND]);
    await screen.findByRole("option", { name: "첫째 (가상)" });
    expect(screen.getAllByRole("option").map((option) => option.textContent)).toEqual([
      "계좌를 골라 주세요", "첫째 (가상)", "둘째 (가상)", "셋째 (가상)"]);
    expect(screen.queryByLabelText("이 계좌에서 담을 수량")).toBeNull();
    expect(screen.getByRole("button", { name: "변경" })).toBeDisabled();
  });

  it("미배정에서 담을 수 있으면 사지 않는다", async () => {
    const { onSaved, onShortage, sent } = show([FIRST]);
    await changeTo("65");
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(sent("PATCH", "/allocations/al-s-1")[0]?.body).toEqual({ quantity: "65" });
    expect(onShortage).not.toHaveBeenCalled();
    expect(sent("POST", "/transactions")).toHaveLength(0);
  });

  it("모자라면 매수 창으로 넘긴다", async () => {
    const { onSaved, onShortage } = show([FIRST]);
    await changeTo("75");
    await waitFor(() => expect(onShortage).toHaveBeenCalledWith(expect.objectContaining({ shortfall: "5", portfolioQuantity: "75" })));
    expect(onSaved).not.toHaveBeenCalled();
  });

  it("줄이면 서버가 계산한 수량을 그 배정에서 매도하고, 동의 전에는 아무것도 저장하지 않는다", async () => {
    const { onSaved, sent } = show([FIRST]);
    await changeTo("45");
    expect(await screen.findByRole("heading", { name: "매도하시겠습니까?" })).toBeInTheDocument();
    expect(screen.getByLabelText("수량")).toHaveValue("15");
    expect(screen.getByLabelText("수량")).toHaveAttribute("readonly");
    await waitFor(() => expect(screen.getByLabelText("단가")).toHaveValue("50000"));
    expect(sent("POST", "/transactions").filter((call) => call.path === "/transactions")).toHaveLength(0);
    expect(sent("PATCH", "/allocations")).toHaveLength(0);
    fireEvent.click(screen.getByRole("button", { name: "동의하고 매도" }));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(sent("POST", "/transactions").find((call) => call.path === "/transactions")?.body).toMatchObject({
      accountId: "a-1", entryType: "SELL", instrumentId: "i-x", quantity: "15", unitPrice: "50000",
      allocationReductions: [{ allocationId: "al-s-1", quantity: "15" }],
    });
  });

  it("매도하지 않고 배정만 줄일 수도 있다", async () => {
    const { onSaved, sent } = show([FIRST]);
    await changeTo("45");
    fireEvent.click(await screen.findByRole("button", { name: "매도하지 않고 미배정으로 돌리기" }));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(sent("PATCH", "/allocations/al-s-1")[0]?.body).toEqual({ quantity: "45" });
  });

  it("음수나 글자는 막는다", async () => {
    const { sent } = show([FIRST]);
    for (const bad of ["-1", "abc", "1e3"]) {
      await screen.findByLabelText("이 계좌에서 담을 수량");
      fireEvent.change(screen.getByLabelText("이 계좌에서 담을 수량"), { target: { value: bad } });
      expect(screen.getByRole("alert")).toHaveTextContent("0 이상의 숫자만");
      expect(screen.getByRole("button", { name: "변경" })).toBeDisabled();
    }
    expect(sent("PATCH", "/allocations")).toHaveLength(0);
  });
});
