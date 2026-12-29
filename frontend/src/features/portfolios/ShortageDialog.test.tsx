import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { json, ok, stubApi } from "../../test/fakeApi";
import { type ShareTarget, ShortageDialog, setShare } from "./ShortageDialog";

const US: ShareTarget = {
  accountId: "a-1", accountName: "해외", accountKind: "VIRTUAL", currency: "USD", assetSlotId: "s-1",
  instrument: { id: "i-us", name: "가상종목 US", symbol: "KHUS", currency: "USD" },
};
const PREVIEW = {
  resultingQuantity: "10", resultingCash: "-1000", cashCurrency: "USD", tradeAmount: "1000", cashShortfall: "1000",
  cashNeededKrw: "1400000", fxRate: "1400", fxRateAsOf: "2026-12-28T00:00:00Z", allocationImpacts: [],
};
const error = (status: number, code: string, details: object) =>
  json(status, { error: { code, message: "거절", details }, meta: { requestId: "t" } });

function show(target: ShareTarget, onSaved = vi.fn(), save = () => ok({}, 201), kind: "REAL" | "VIRTUAL" | null = "VIRTUAL") {
  const api = stubApi((call) => {
    if (call.path === "/market-data/refreshes") return ok({ refreshId: "r", status: "DONE", targetCount: 1, updatedCount: 1, failedCount: 0, skippedCount: 0 }, 202);
    if (call.path === "/instruments/i-us/quote") return ok({ instrumentId: "i-us", currency: "USD", price: "100", priceAsOf: "2026-12-28T00:00:00Z", freshness: "FRESH", priceSource: "LIVE" });
    if (call.path.startsWith("/accounts")) return ok({ items: [{ id: "a-1", name: "해외", kind: "VIRTUAL" }, { id: "a-2", name: "연금", kind: "VIRTUAL" }, { id: "a-3", name: "증권사", kind: "REAL" }], nextCursor: null });
    if (call.path === "/transactions/previews") return ok(PREVIEW);
    if (call.path === "/transactions") return save();
    return undefined;
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <ShortageDialog shortage={{ target, shortfall: "10", portfolioQuantity: "30" }} portfolio={{ id: "p-1", name: "장기", kind }} onSaved={onSaved} onClose={vi.fn()} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { ...api, onSaved, saves: () => api.calls.filter((call) => call.path === "/transactions") };
}

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () { this.setAttribute("open", ""); };
  HTMLDialogElement.prototype.close = function () { this.removeAttribute("open"); };
});
afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("모자란 만큼 추가 (AT-89~91)", () => {
  it("현재가로 단가를 채우고, USD 현금이 모자라면 환율과 함께 입금할지 묻는다", async () => {
    const { saves, onSaved } = show(US);
    await waitFor(() => expect(screen.getByLabelText("단가")).toHaveValue("100"));
    // 담는 단가는 언제나 현재가다(AT-92).
    expect(screen.getByLabelText("단가")).toHaveAttribute("readonly");
    expect(screen.queryByRole("button", { name: "현재가로 채우기" })).toBeNull();
    expect(screen.getByLabelText("수량")).toHaveAttribute("readonly");
    expect(await screen.findByText(/현금이 1,000 USD 부족합니다. 입금하시겠습니까/)).toBeInTheDocument();
    expect(screen.getByText(/환율 1 USD = 1,400 KRW .* 약 1,400,000원/)).toBeInTheDocument();
    expect(saves()).toHaveLength(0);
    fireEvent.click(screen.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(saves()[0]?.body).toMatchObject({
      entryType: "BUY", instrumentId: "i-us", quantity: "10", unitPrice: "100", currency: "USD", depositShortfall: true,
      portfolioId: "p-1", portfolioQuantity: "30",
    });
  });

  it("매수할 계좌를 바꾸면 그 계좌로 계산하고, 나머지는 원래 계좌에서 담는다 (AT-95)", async () => {
    const { calls, saves, onSaved } = show(US);
    const account = await screen.findByLabelText("매수할 계좌");
    expect(account).toHaveValue("a-1");
    await screen.findByRole("option", { name: "연금 (가상)" });
    fireEvent.change(account, { target: { value: "a-2" } });
    expect(screen.getByText("해외에 남은 보유분도 함께 담아 모두 30주가 됩니다.")).toBeInTheDocument();
    fireEvent.click(await screen.findByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(calls.filter((call) => call.path === "/transactions/previews").at(-1)?.body).toMatchObject({ accountId: "a-2" });
    expect(saves()[0]?.body).toMatchObject({
      accountId: "a-2", quantity: "10", portfolioId: "p-1", portfolioQuantity: "30", portfolioRestAccountId: "a-1",
    });
  });

  it("포트폴리오와 구분이 같은 계좌만 고를 수 있고, 섞으려 하면 알림이 뜬다 (AT-96)", async () => {
    show(US, vi.fn(), () => error(409, "ACCOUNT_KIND_MISMATCH", {}));
    await screen.findByRole("option", { name: "연금 (가상)" });
    expect(screen.queryByRole("option", { name: /증권사/ })).toBeNull();
    expect(screen.getByText("가상 포트폴리오라 가상 계좌만 고를 수 있습니다.")).toBeInTheDocument();
    fireEvent.click(await screen.findByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }));
    const alert = await screen.findByRole("alertdialog");
    expect(alert).toHaveTextContent("실물과 가상은 함께 담을 수 없습니다");
    fireEvent.click(within(alert).getByRole("button", { name: "확인" }));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
  });

  it("다른 포트폴리오의 전량 배정은 동의한 뒤에만 고정한다", async () => {
    let first = true;
    const { saves, onSaved } = show({ ...US, instrument: null }, vi.fn(), () => {
      const refused = first;
      first = false;
      return refused ? error(409, "ALLOCATION_CONFLICT", {}) : ok({}, 201);
    });
    fireEvent.click(screen.getByRole("button", { name: "동의하고 입금" }));
    fireEvent.click(await screen.findByRole("button", { name: "그 배정을 고정하고 입금" }));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(saves()[0]?.body).toMatchObject({ entryType: "CASH_IN", cashAmount: "10", currency: "USD" });
    expect(saves()[0]?.body).not.toHaveProperty("fixWholeAllocation");
    expect(saves()[1]?.body).toMatchObject({ fixWholeAllocation: true });
  });

  it("보유가 모자라면 서버가 준 부족 수량을 돌려주고, 다른 오류는 그대로 던진다", async () => {
    let code = "ALLOCATION_EXCEEDED";
    stubApi((call) => call.method === "GET"
      ? ok({ items: [{ allocationId: "al", assetSlotId: "s-1", version: 0, quantity: "20" }], nextCursor: null })
      : error(422, code, { shortfall: "7" }));
    expect(await setShare("p-1", US, "30")).toMatchObject({ shortfall: "7", portfolioQuantity: "30" });
    code = "VERSION_CONFLICT";
    await expect(setShare("p-1", US, "30")).rejects.toThrow();
  });
});
