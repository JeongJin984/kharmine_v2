import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { routes } from "../../app/routes";
import { type RecordedCall, apiError, ok, stubApi } from "../../test/fakeApi";

function renderAt(path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return router;
}

const SUMMARY = { totalValueKrw: "0", knownValueKrw: "0", calculationStatus: "COMPLETE", freshness: "FRESH", priceSource: "MOCK", unknownAssetSlotIds: [] };
const ACCOUNT = { id: "a-1", name: "계좌1", institutionLabel: "가상증권", memo: null, tradeAffectsCashDefault: true, status: "ACTIVE", version: 3, createdAt: "2026-12-01T00:00:00Z" };
const BUY = {
  entryId: "t-1", accountId: "a-1", revisionNo: 1, deleted: false, version: 0, entryType: "BUY", tradeDate: "2026-12-10",
  instrumentId: "i-x", symbol: "KHX", instrumentName: "가상종목 X", currency: "KRW", quantity: "10.0000000000", unitPrice: "50000.0000000000",
  feeAmount: null, taxAmount: null, cashAmount: null, affectsCash: false, adjustmentTarget: null, note: null,
  createdAt: "2026-12-10T01:00:00Z", revisedAt: "2026-12-10T01:00:00Z",
};

function base(call: RecordedCall): Response | undefined {
  if (call.method === "GET" && call.path === "/me") {
    return ok({ id: "u-1", email: "a@example.com", nickname: "가람", accountStatus: "ACTIVE", communityRestrictedUntil: null, permissions: [], version: 7 });
  }
  if (call.path === "/market-data/status") {
    return ok({ priceSource: "MOCK", lastUpdatedAt: null, lastFailureAt: null, freshness: "FRESH", pastFxRateDate: null, refreshButtonCooldownSeconds: 30 });
  }
  if (call.path === "/market-data/refreshes") {
    return ok({ refreshId: "r", status: "DONE", targetCount: 0, updatedCount: 0, failedCount: 0, skippedCount: 0 }, 202);
  }
  if (call.path.startsWith("/market-data/refreshes/")) {
    return ok({ refreshId: "r", status: "DONE", targetCount: 0, updatedCount: 0, failedCount: 0, skippedCount: 0 });
  }
  if (call.path.startsWith("/accounts") && call.method === "GET") {
    return ok({ items: [ACCOUNT], nextCursor: null });
  }
  if (call.path.startsWith("/assets")) {
    const item = { assetSlotId: "s-1", accountId: "a-1", accountName: "계좌1", institutionLabel: "가상증권", kind: "SECURITY", instrumentId: "i-u", symbol: "KHUS", instrumentName: "가상종목 US", market: "XNAS", currency: "USD", quantity: "1", averageCost: null, price: null, priceAsOf: null, fxRate: null, valueKrw: null, calculationStatus: "INCOMPLETE", freshness: "MISSING", priceSource: null, lastEntryDate: null, allocationStatus: "UNALLOCATED", unallocatedQuantity: "1", allocations: [] };
    return ok({ view: "ACCOUNT", valuedAt: "2026-12-10T01:00:00Z", items: [item], instruments: [], filteredSubtotal: SUMMARY, unfilteredSummary: SUMMARY });
  }
  if (call.path.startsWith("/transactions?")) {
    return ok({ items: [BUY], nextCursor: null });
  }
  if (call.path === "/me/blocks" || call.path.startsWith("/report-tags")) {
    return ok({ items: [], nextCursor: null });
  }
  return undefined;
}

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("계좌 상세 보유 (S14)", () => {
  it("수량이 0인 자산은 보이지 않고, 마이너스 현금은 보인다", async () => {
    const item = { assetSlotId: "s-1", accountId: "a-1", accountName: "계좌1", institutionLabel: null, kind: "SECURITY", instrumentId: "i-1", symbol: "KHX", instrumentName: "보유종목", market: "XKRX", currency: "KRW", quantity: "0.5000000000", averageCost: null, price: null, priceAsOf: null, fxRate: null, valueKrw: null, calculationStatus: "INCOMPLETE", freshness: "MISSING", priceSource: null, lastEntryDate: null, allocationStatus: "UNALLOCATED", unallocatedQuantity: "1", allocations: [] };
    const items = [
      item,
      { ...item, assetSlotId: "s-2", instrumentName: "다판종목", quantity: "0.0000000000" },
      { ...item, assetSlotId: "s-3", kind: "CASH", currency: "KRW", quantity: "-2000.0000000000" },
      { ...item, assetSlotId: "s-4", kind: "CASH", currency: "USD", quantity: "0" },
    ];
    stubApi((call) =>
      call.path.startsWith("/assets")
        ? ok({ view: "ACCOUNT", valuedAt: "2026-12-10T01:00:00Z", items, instruments: [], filteredSubtotal: SUMMARY, unfilteredSummary: SUMMARY })
        : base(call));
    renderAt("/accounts/a-1");
    expect(await screen.findByText("보유종목 (KHX)")).toBeInTheDocument();
    expect(screen.getByRole("cell", { name: "현금 (KRW)" })).toBeInTheDocument();
    expect(screen.queryByText("다판종목 (KHX)")).not.toBeInTheDocument();
    expect(screen.queryByRole("cell", { name: "현금 (USD)" })).not.toBeInTheDocument();
  });
});

describe("탈퇴 (S13 계정, AUTH-07)", () => {
  it("비밀번호를 다시 확인한 뒤에만 탈퇴를 보내고, 끝나면 로그인 화면에 접수 안내를 보인다", async () => {
    let withdrawn = false;
    const { calls } = stubApi((call) => {
      if (call.path === "/me" && withdrawn) {
        return apiError(401, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다.");
      }
      if (call.path === "/reauthentications") {
        return (call.body as { password: string }).password === "맞는 비밀번호입니다"
          ? ok({ validUntil: "2026-12-22T00:05:00Z" })
          : apiError(401, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다.");
      }
      if (call.path === "/me/withdrawal-requests") {
        withdrawn = true;
        return ok({ id: "w-1", status: "REQUESTED", requestedAt: "2026-12-22T00:00:00Z" }, 202);
      }
      return base(call);
    });
    const router = renderAt("/settings/account");
    const submit = await screen.findByRole("button", { name: "탈퇴 요청" });
    expect(submit).toBeDisabled();
    fireEvent.change(screen.getByLabelText("비밀번호 재확인"), { target: { value: "틀린 비밀번호" } });
    expect(submit).toBeDisabled();
    fireEvent.click(screen.getByLabelText(/되돌릴 수 없음을/));
    fireEvent.click(submit);
    expect(await screen.findByRole("alert")).toHaveTextContent("비밀번호가 올바르지 않습니다");
    expect(calls.some((call) => call.path === "/me/withdrawal-requests")).toBe(false);

    fireEvent.change(screen.getByLabelText("비밀번호 재확인"), { target: { value: "맞는 비밀번호입니다" } });
    fireEvent.click(submit);
    expect(await screen.findByText(/탈퇴 요청을 접수했습니다/)).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/login");
    const sent = calls.filter((call) => call.path === "/me/withdrawal-requests");
    expect(sent).toHaveLength(1);
    expect(sent[0]?.headers.get("Idempotency-Key")).toMatch(/^[0-9a-f-]{36}$/);
  });
});

describe("닉네임 (S13 프로필)", () => {
  it("읽은 버전을 붙여 바꾼다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path === "/me/badge-preferences") {
        return ok({ enabled: false, hiddenInstrumentIds: [], version: 0 });
      }
      if (call.path === "/me" && call.method === "PATCH") {
        return ok({ id: "u-1", email: "a@example.com", nickname: "새이름", accountStatus: "ACTIVE", communityRestrictedUntil: null, permissions: [], version: 8 });
      }
      return base(call);
    });
    renderAt("/settings/profile");
    fireEvent.change(await screen.findByLabelText(/^닉네임 \(/), { target: { value: "새이름" } });
    fireEvent.click(screen.getByRole("button", { name: "닉네임 변경" }));
    expect(await screen.findByText("새이름 님")).toBeInTheDocument();
    const patch = calls.find((call) => call.path === "/me" && call.method === "PATCH");
    expect(patch?.body).toEqual({ nickname: "새이름" });
    expect(patch?.headers.get("If-Match")).toBe('"v7"');
  });
});

describe("거래 정정 (S05·S14)", () => {
  it("원래 값을 채워 두고, 바꾼 값과 원래의 현금 반영 여부를 버전과 함께 보낸다", async () => {
    const { calls } = stubApi((call) => {
      if (call.method === "PATCH" && call.path === "/transactions/t-1") {
        return ok({ transaction: { ...BUY, quantity: "12", revisionNo: 2, version: 1 }, changedHoldings: [], recalculationJobId: null });
      }
      return base(call);
    });
    renderAt("/transactions");
    const row = await screen.findByRole("row", { name: /매수/ });
    expect(row).toHaveTextContent("가상종목 X (KHX)");
    fireEvent.click(within(row).getByRole("button", { name: "정정" }));
    const form = screen.getByRole("form", { name: "거래 정정" });
    expect(within(form).getByLabelText("수량")).toHaveValue("10");
    expect(within(form).getByLabelText("단가")).toHaveValue("50000");
    expect(within(form).queryByRole("button", { name: "결과 미리보기" })).toBeNull();
    fireEvent.change(within(form).getByLabelText("수량"), { target: { value: "12" } });
    fireEvent.click(within(form).getByRole("button", { name: "정정 저장" }));
    await waitFor(() => expect(screen.queryByRole("form", { name: "거래 정정" })).toBeNull());
    const patch = calls.find((call) => call.method === "PATCH");
    expect(patch?.headers.get("If-Match")).toBe('"v0"');
    expect(patch?.body).toEqual({
      accountId: "a-1", entryType: "BUY", tradeDate: "2026-12-10", currency: "KRW", instrumentId: "i-x", quantity: "12", unitPrice: "50000", affectsCash: false,
    });
  });
});

describe("계좌 삭제 (S03·S14)", () => {
  it("이름을 그대로 입력하고 비밀번호를 확인해야 지운다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path === "/reauthentications") {
        return ok({ validUntil: "2026-12-22T00:05:00Z" });
      }
      if (call.method === "DELETE" && call.path === "/accounts/a-1") {
        return new Response(null, { status: 204 });
      }
      return base(call);
    });
    const router = renderAt("/accounts/a-1");
    const form = await screen.findByRole("form", { name: "계좌 삭제", hidden: true });
    const submit = within(form).getByRole("button", { name: "계좌와 거래 삭제", hidden: true });
    fireEvent.change(within(form).getByLabelText("비밀번호 재확인"), { target: { value: "비밀번호" } });
    fireEvent.change(within(form).getByLabelText(/계좌 이름을 그대로/), { target: { value: "계좌" } });
    expect(submit).toBeDisabled();
    fireEvent.change(within(form).getByLabelText(/계좌 이름을 그대로/), { target: { value: "계좌1" } });
    fireEvent.click(submit);
    await waitFor(() => expect(router.state.location.pathname).toBe("/accounts"));
    const order = calls.filter((call) => call.path === "/reauthentications" || call.method === "DELETE").map((call) => call.path);
    expect(order).toEqual(["/reauthentications", "/accounts/a-1"]);
    expect(calls.find((call) => call.method === "DELETE")?.headers.get("If-Match")).toBe('"v3"');
  });
});

describe("자산 필터 (S04)", () => {
  it("수량이 0인 항목은 계좌별·종목별 보기 모두에서 숨긴다", async () => {
    const cash = { assetSlotId: "s-krw", accountId: "a-1", accountName: "계좌1", accountKind: "VIRTUAL", institutionLabel: null, kind: "CASH", instrumentId: null, symbol: null, instrumentName: null, market: null, currency: "KRW", quantity: "1000.0000000000", averageCost: null, returnPct: null, price: null, priceAsOf: null, fxRate: null, valueKrw: "1000", calculationStatus: "COMPLETE", freshness: "FRESH", priceSource: null, lastEntryDate: null, allocationStatus: "UNALLOCATED", unallocatedQuantity: "1000", allocations: [] };
    const empty = { ...cash, assetSlotId: "s-usd", currency: "USD", quantity: "0.0000000000", valueKrw: "0" };
    const group = (item: typeof cash, accounts: (typeof cash)[]) => ({ ...item, valuation: SUMMARY, accounts });
    stubApi((call) =>
      call.path.startsWith("/assets")
        ? ok({ view: "ACCOUNT", valuedAt: "2026-12-10T01:00:00Z", items: [cash, empty], instruments: [group(cash, [cash, { ...cash, assetSlotId: "s-old", quantity: "0" }]), group(empty, [empty])], filteredSubtotal: SUMMARY, unfilteredSummary: SUMMARY })
        : base(call),
    );
    renderAt("/assets");
    expect(await screen.findByRole("cell", { name: /KRW/ })).toBeInTheDocument();
    expect(screen.queryByRole("cell", { name: /USD/ })).toBeNull();

    fireEvent.click(screen.getByRole("radio", { name: "종목별" }));
    expect(await screen.findByText(/수량 1,000/)).toHaveTextContent("계좌 1개");
    expect(screen.queryByText(/USD/, { selector: "summary" })).toBeNull();
  });

  it("내 보유에 있는 값만 고를 수 있고 서버에 그대로 보낸다", async () => {
    const { calls } = stubApi(base);
    renderAt("/assets");
    const market = await screen.findByLabelText("시장");
    await waitFor(() => expect(within(market).getByRole("option", { name: "XNAS" })).toBeInTheDocument());
    fireEvent.change(market, { target: { value: "XNAS" } });
    fireEvent.change(screen.getByLabelText("배정"), { target: { value: "UNALLOCATED" } });
    fireEvent.change(screen.getByLabelText("기관명"), { target: { value: "가상증권" } });
    await waitFor(() =>
      expect(
        calls.some((call) => {
          const query = new URLSearchParams(call.path.split("?")[1]);
          return query.get("market") === "XNAS" && query.get("allocationStatus") === "UNALLOCATED" && query.get("institutionLabel") === "가상증권";
        }),
      ).toBe(true),
    );
    expect(await screen.findByText(/전체 합계는 필터와 무관합니다/)).toBeInTheDocument();
  });
});
