import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { routes } from "../../app/routes";
import { type RecordedCall, ok, stubApi } from "../../test/fakeApi";

const PORTFOLIO_ID = "0193f0a0-0000-7000-8000-0000000000a1";
const X = "0193f0a0-0000-7000-8000-00000000000a";
const Y = "0193f0a0-0000-7000-8000-00000000000b";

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

function valuation(overrides: Record<string, unknown> = {}) {
  return {
    valuationAt: "2026-12-21T15:05:00Z",
    totalValueKrw: "10000000.0000000000",
    knownValueKrw: "10000000.0000000000",
    calculationStatus: "COMPLETE",
    freshness: "FRESH",
    priceSource: "MOCK",
    priceAsOfMin: "2026-12-21T14:59:00Z",
    priceAsOfMax: "2026-12-21T14:59:00Z",
    unknownAssetSlotIds: [],
    excludedAssetSlotIds: [],
    outOfBandCount: 2,
    profitKrw: null,
    returnPct: null,
    returnExcludedCount: 0,
    snapshotId: "snap-1",
    recalculationPending: false,
    ...overrides,
  };
}

const PLAN = {
  versionNumber: 1,
  effectiveFrom: "2026-12-21T15:00:00Z",
  title: "장기 성장 계획",
  summary: "가상 종목으로 만든 계획",
  readingMinutes: 3,
  changeReason: "최초 계획 수립",
  defaultTolerancePp: "3.000000",
};

function portfolio(overrides: Record<string, unknown> = {}) {
  return {
    portfolioId: PORTFOLIO_ID,
    name: "장기 성장",
    description: null,
    baseCurrency: "KRW",
    status: "ACTIVE",
    createdAt: "2026-12-20T00:00:00Z",
    version: 0,
    currentPlan: PLAN,
    valuation: valuation(),
    ...overrides,
  };
}

function item(key: string, name: string | null, values: [string | null, string | null, string | null, string | null], state: string) {
  const cash = key.startsWith("CASH:");
  return {
    key,
    kind: cash ? "CASH" : "SECURITY",
    instrumentId: cash ? null : key.slice("SECURITY:".length),
    symbol: cash ? null : `KH${name}`,
    name: cash ? null : `가상종목 ${name}`,
    market: cash ? null : "XKRX",
    currency: "KRW",
    valueKrw: values[0],
    targetWeightPct: values[1],
    currentWeightPct: values[2],
    driftPp: values[3],
    tolerancePp: "3.000000",
    driftState: state,
    averageCost: null,
    returnPct: null,
  };
}

const FIXTURE_ITEMS = [
  item(`SECURITY:${X}`, "X", ["4500000.0000000000", "40.000000", "45.000000", "5.000000"], "OUT_OF_BAND"),
  item(`SECURITY:${Y}`, "Y", ["2500000.0000000000", "30.000000", "25.000000", "-5.000000"], "OUT_OF_BAND"),
  item("CASH:KRW", null, ["1000000.0000000000", "10.000000", "10.000000", "0.000000"], "IN_BAND"),
];

const EMPTY_REPORTS = { pinned: null, items: [], nextCursor: null, prevCursor: null };

/** 로그인한 사용자와 화면 공통 호출의 기본 응답. */
function common(call: RecordedCall): Response | undefined {
  if (call.path === "/me") {
    return ok({ id: "u-1", email: "jay@example.com", nickname: "제이", accountStatus: "ACTIVE", permissions: [], version: 1 });
  }
  if (call.path === "/market-data/status") {
    return ok({ priceSource: "MOCK", lastUpdatedAt: null, lastFailureAt: null, freshness: "FRESH", pastFxRateDate: null, refreshButtonCooldownSeconds: 30 });
  }
  if (call.method === "POST" && call.path === "/market-data/refreshes") {
    return ok({ refreshId: "r-1", status: "DONE", targetCount: 0, updatedCount: 0, failedCount: 0, skippedCount: 0 }, 202);
  }
  if (call.path.startsWith("/accounts")) {
    return ok({ items: [], nextCursor: null });
  }
  if (call.path === "/report-tags" || call.path.startsWith("/report-tags?")) {
    return ok({ items: [{ tagId: "tag-1", name: "분석", reportCount: 2, version: 0 }, { tagId: "tag-2", name: "배당", reportCount: 1, version: 0 }] });
  }
  return undefined;
}

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("대시보드 (S02)", () => {
  it("이름을 똑같이 적어야 포트폴리오를 지우고, 보관한 것도 지울 수 있다", async () => {
    HTMLDialogElement.prototype.showModal = function () { this.setAttribute("open", ""); };
    HTMLDialogElement.prototype.close = function () { this.removeAttribute("open"); };
    let deleted = false;
    const { calls } = stubApi(({ method, path }) => {
      if (method === "DELETE") {
        deleted = true;
        return new Response(null, { status: 204 });
      }
      if (path === "/portfolios") {
        return ok({ items: deleted ? [] : [portfolio({ status: "ARCHIVED" })], nextCursor: null });
      }
      if (path.startsWith(`/portfolios/${PORTFOLIO_ID}/reports`)) {
        return ok({ pinned: null, items: [], nextCursor: null, prevCursor: null });
      }
      if (path.startsWith(`/portfolios/${PORTFOLIO_ID}`)) {
        return ok({ portfolio: portfolio({ status: "ARCHIVED" }), items: [], holdings: [], partial: false, draftVersion: 0 });
      }
      return ok({ items: [], nextCursor: null });
    });
    const router = renderAt(`/portfolios/${PORTFOLIO_ID}`);
    fireEvent.click(await screen.findByRole("button", { name: "포트폴리오 삭제" }));
    const dialog = screen.getByRole("dialog", { name: "포트폴리오를 삭제하시겠습니까?" });
    const confirm = within(dialog).getByRole("button", { name: "삭제" });
    expect(confirm).toHaveProperty("disabled", true);
    fireEvent.change(within(dialog).getByRole("textbox"), { target: { value: "장기" } });
    expect(confirm).toHaveProperty("disabled", true);
    fireEvent.change(within(dialog).getByRole("textbox"), { target: { value: "장기 성장" } });
    fireEvent.click(confirm);
    await waitFor(() => expect(router.state.location.pathname).toBe("/portfolios"));
    const call = calls.find((c) => c.method === "DELETE") as RecordedCall;
    expect(call.path).toBe(`/portfolios/${PORTFOLIO_ID}`);
    expect(call.body).toEqual({ confirmName: "장기 성장" });
    expect(call.headers.get("If-Match")).toMatch(/^"v\d+"$/);
  });

  it("보관함과 미확인 평가를 구분하고 허용 초과 항목만 펼친다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path === "/assets") {
        return ok({ items: [], instruments: [], unfilteredSummary: valuation() });
      }
      if (call.path === "/portfolios") {
        return ok({ items: [
          portfolio(),
          portfolio({ portfolioId: "archived", name: "지난 계획", status: "ARCHIVED" }),
          portfolio({ portfolioId: "stale", name: "연금", valuation: valuation({ freshness: "STALE", outOfBandCount: 0 }) }),
          portfolio({ portfolioId: "draft", name: "현금 대기", status: "DRAFT", currentPlan: null }),
        ] });
      }
      if (call.path === `/portfolios/${PORTFOLIO_ID}`) {
        return ok({ portfolio: portfolio(), items: FIXTURE_ITEMS, holdings: [] });
      }
      return common(call);
    });
    renderAt("/");

    const table = await screen.findByRole("table", { name: "이탈 요약" });
    expect(await within(table).findByText("+5%p")).toHaveClass("up");
    expect(within(table).getByText("-5%p")).toHaveClass("dn");
    expect(within(table).queryByText("현금 (KRW)")).not.toBeInTheDocument();
    expect(screen.queryByText("지난 계획")).not.toBeInTheDocument();
    expect(screen.getByText("확인 필요")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /계획 작성/ })).toHaveAttribute("href", "/portfolios/draft/plan");
    expect(calls.filter((call) => call.path.startsWith("/portfolios/"))).toHaveLength(1);
  });
});

describe("포트폴리오 목록 (S06)", () => {
  it("포트폴리오마다 수익률을 보여 주고, 계산할 수 없으면 비운다 (AT-92)", async () => {
    stubApi((call) => call.path === "/portfolios"
      ? ok({ items: [
          portfolio({ name: "이익", kind: "REAL", valuation: valuation({ returnPct: "24.509999" }) }),
          portfolio({ portfolioId: "loss", name: "손실", kind: "VIRTUAL", valuation: valuation({ returnPct: "-3.200000", returnExcludedCount: 1 }) }),
          portfolio({ portfolioId: "none", name: "모름" }),
        ], nextCursor: null })
      : common(call));
    renderAt("/portfolios");
    const row = async (name: RegExp) => within(await screen.findByRole("row", { name }));
    expect((await row(/이익/)).getByText("+24.51%")).toHaveClass("up");
    expect((await row(/손실/)).getByText("-3.2%")).toHaveClass("dn");
    // 실물·가상 라벨, 비어 있으면 라벨이 없다(AT-96).
    expect((await row(/이익/)).getByText("실물")).toBeInTheDocument();
    expect((await row(/손실/)).getByText("가상")).toBeInTheDocument();
    expect((await row(/모름/)).queryByText(/^(실물|가상)$/)).toBeNull();
    expect((await row(/모름/)).getByText("–")).toBeInTheDocument();
    expect(screen.getByText(/지원하지 않는 종목은 뺐습니다/)).toBeInTheDocument();
  });
});

describe("포트폴리오 상세 (S07)", () => {
  it("담은 단가 대비 전체·종목별 수익률을 보여 주고, 모르는 것은 비운다 (AT-92)", async () => {
    stubApi((call) => {
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}/reports`)) {
        return ok(EMPTY_REPORTS);
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}`)) {
        const [x, y, cash] = FIXTURE_ITEMS;
        return ok({
          portfolio: portfolio({ valuation: valuation({ profitKrw: "-305000.4", returnPct: "-24.497992", returnExcludedCount: 1 }) }),
          items: [{ ...x, averageCost: "41666.6666666667", price: "50000.0000000000", returnPct: "20.000000" }, y, cash],
          holdings: [], partialView: false, draftVersion: 1,
        });
      }
      return common(call);
    });
    renderAt(`/portfolios/${PORTFOLIO_ID}`);
    const table = await screen.findByRole("table", { name: "구성 항목" });
    const x = within(table).getByRole("row", { name: /가상종목 X/ });
    expect(within(x).getByText("41,666.67 KRW")).toBeInTheDocument();
    // 현재가는 담은 단가 옆에 상장 통화로 보여 준다.
    expect(within(x).getByText("50,000 KRW")).toBeInTheDocument();
    expect(within(x).getByText("+20%")).toHaveClass("up");
    // 단가·현재가·수익률을 모르는 종목은 셋 다 비운다.
    expect(within(within(table).getByRole("row", { name: /가상종목 Y/ })).getAllByText("–")).toHaveLength(3);
    const summary = screen.getByRole("region", { name: "평가 요약" });
    expect(within(summary).getByText("-24.5%")).toHaveClass("dn");
    expect(summary).toHaveTextContent("(-305,000원)");
    expect(summary).toHaveTextContent("종목 1개는 뺐습니다");
  });

  it("서버가 계산한 현재·목표·이탈·허용을 그대로 보여 준다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}/reports`)) {
        return ok(EMPTY_REPORTS);
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}/plan-draft`)) {
        return undefined;
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}`)) {
        return ok({ portfolio: portfolio(), items: FIXTURE_ITEMS, holdings: [], partialView: false, draftVersion: 1 });
      }
      return common(call);
    });
    renderAt(`/portfolios/${PORTFOLIO_ID}`);

    const table = await screen.findByRole("table", { name: "구성 항목" });
    const x = within(table).getByRole("row", { name: /가상종목 X/ });
    expect(within(x).getByText("4,500,000원")).toBeInTheDocument();
    expect(within(x).getByText("40")).toBeInTheDocument();
    expect(within(x).getByText("45")).toBeInTheDocument();
    // 이탈은 %p다. +5%가 아니다.
    expect(within(x).getByText("+5%p")).toBeInTheDocument();
    // 초과는 빨강 ▲, 미달은 파랑 ▼. 색만으로 구분하지 않도록 기호와 부호를 함께 쓴다.
    expect(within(x).getByText("+5%p")).toHaveClass("up");
    expect(within(x).getByText("+5%p")).toHaveTextContent("▲ +5%p");
    expect(within(x).getByText("±3%p")).toBeInTheDocument();
    expect(within(x).getByText("허용 초과")).toBeInTheDocument();
    const y = within(table).getByRole("row", { name: /가상종목 Y/ });
    expect(within(y).getByText("-5%p")).toHaveClass("dn");
    expect(within(y).getByText("-5%p")).toHaveTextContent("▼ -5%p");
    const cash = within(table).getByRole("row", { name: /현금 \(KRW\)/ });
    expect(within(cash).getByText("0%p")).toBeInTheDocument();
    expect(within(cash).getByText("범위 안")).toBeInTheDocument();

    const summary = screen.getByRole("region", { name: "평가 요약" });
    expect(within(summary).getByText("10,000,000원")).toBeInTheDocument();
    expect(within(summary).getByText("모의 시세")).toBeInTheDocument();
    expect(within(summary).getByText(/본인이 입력한 기록 기준/)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "장기 성장 계획" })).toHaveAttribute(
      "href",
      `/portfolios/${PORTFOLIO_ID}/plans/1/report`,
    );
    // 화면을 열 때 이 포트폴리오 범위로 시세 갱신을 요청한다.
    await waitFor(() =>
      expect(calls.find((call) => call.method === "POST" && call.path === "/market-data/refreshes")?.body).toEqual({
        scope: "PORTFOLIO",
        trigger: "PAGE_OPEN",
        targetId: PORTFOLIO_ID,
      }),
    );
  });

  it("가격이 하나라도 없으면 총액과 비중을 지어내지 않는다", async () => {
    stubApi((call) => {
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}/reports`)) {
        return ok(EMPTY_REPORTS);
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}`)) {
        return ok({
          portfolio: portfolio({
            valuation: valuation({
              totalValueKrw: null,
              knownValueKrw: "7500000.0000000000",
              calculationStatus: "INCOMPLETE",
              freshness: "MISSING",
              unknownAssetSlotIds: ["slot-y"],
              outOfBandCount: 0,
              recalculationPending: true,
            }),
          }),
          items: [
            item(`SECURITY:${X}`, "X", ["4500000.0000000000", "40.000000", null, null], "NOT_CALCULABLE"),
            item(`SECURITY:${Y}`, "Y", [null, "30.000000", null, null], "NOT_CALCULABLE"),
          ],
          holdings: [],
          partialView: false,
          draftVersion: 1,
        });
      }
      return common(call);
    });
    renderAt(`/portfolios/${PORTFOLIO_ID}`);

    const table = await screen.findByRole("table", { name: "구성 항목" });
    const y = within(table).getByRole("row", { name: /가상종목 Y/ });
    // 값이 없으면 0이 아니라 "–"다.
    expect(within(y).getAllByText("–").length).toBeGreaterThanOrEqual(3);
    expect(within(y).queryByText("0원")).toBeNull();
    expect(within(y).getByText("계산 불가")).toBeInTheDocument();
    const summary = screen.getByRole("region", { name: "평가 요약" });
    expect(within(summary).getByText(/계산 불가/)).toBeInTheDocument();
    expect(within(summary).getByText(/7,500,000원/)).toBeInTheDocument();
    expect(within(summary).getByRole("alert")).toHaveTextContent("100%를 다시 맞추지 않습니다");
    expect(screen.getByText("변경 내용을 평가에 반영하는 중입니다.")).toBeInTheDocument();
  });
});

describe("투자 논리 리포트 (S09·S15)", () => {
  const THESIS = {
    portfolioId: PORTFOLIO_ID,
    portfolioName: "장기 성장",
    versionNumber: 1,
    effectiveFrom: "2026-12-21T15:00:00Z",
    changeReason: "최초 계획 수립",
    title: "<b>장기 성장 계획</b>",
    summary: "요약",
    thesisMarkdown: "## 투자 목적\n\n<script>window.__pwned = true</script>\n\n[위험한 링크](javascript:alert(1))\n\n## 핵심 가설\n성장",
    outline: [
      { level: 2, text: "투자 목적", anchor: "sec-1" },
      { level: 2, text: "핵심 가설", anchor: "sec-2" },
    ],
    targets: [
      { key: `SECURITY:${X}`, kind: "SECURITY", instrumentId: X, symbol: "KHX", name: "가상종목 X", currency: "KRW", label: "가상종목 X (KHX)", targetWeightPct: "40.000000", tolerancePp: "3.000000" },
      { key: "CASH:KRW", kind: "CASH", instrumentId: null, symbol: null, name: null, currency: "KRW", label: "현금 (KRW)", targetWeightPct: "60.000000", tolerancePp: "3.000000" },
    ],
    readingMinutes: 2,
    previousVersionNumber: null,
    nextVersionNumber: null,
  };

  it("뷰어는 그 버전의 목표 표를 보여 주고 시세를 받지 않으며 본문의 HTML을 실행하지 않는다", async () => {
    const { calls } = stubApi((call) =>
      call.path === `/portfolios/${PORTFOLIO_ID}/plans/1/report` ? ok(THESIS) : common(call),
    );
    renderAt(`/portfolios/${PORTFOLIO_ID}/plans/1/report`);

    // 제목의 HTML은 글자로만 보인다.
    expect(await screen.findByRole("heading", { level: 1, name: "<b>장기 성장 계획</b>" })).toBeInTheDocument();
    const targets = screen.getByRole("table", { name: "목표 비중" });
    expect(within(targets).getByRole("row", { name: /가상종목 X \(KHX\)/ })).toHaveTextContent("40");
    expect(within(targets).getByRole("row", { name: /현금 \(KRW\)/ })).toHaveTextContent("±3%p");
    // 목차는 서버가 준 anchor로 본문 제목에 이어진다.
    const toc = screen.getByRole("navigation", { name: "목차" });
    expect(within(toc).getByRole("link", { name: "핵심 가설" })).toHaveAttribute("href", "#sec-2");
    expect(document.getElementById("sec-2")).toHaveTextContent("핵심 가설");
    expect(document.querySelector("script")).toBeNull();
    expect((window as unknown as { __pwned?: boolean }).__pwned).toBeUndefined();
    expect(screen.queryByRole("link", { name: "위험한 링크" })).toBeNull();
    // 발행본에는 편집 버튼이 없고 새 초안 만들기만 있다.
    expect(screen.getByRole("link", { name: "이 버전으로 새 초안 만들기" })).toHaveAttribute(
      "href",
      `/portfolios/${PORTFOLIO_ID}/plan?restore=1`,
    );
    // 목표 표에는 목표와 허용 범위만 있다. 평가액·현재 비중·이탈 열은 없다.
    expect(within(targets).getAllByRole("columnheader").map((header) => header.textContent)).toEqual([
      "항목",
      "목표 %",
      "허용 범위",
    ]);
    // 뷰어는 시세 갱신을 요청하지 않는다.
    expect(calls.some((call) => call.path.startsWith("/market-data/refreshes"))).toBe(false);
  });

  it("목표 비중에는 종목과 현금을 하나씩 추가하고 입력칸 옆에 단위를 보인다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path === `/portfolios/${PORTFOLIO_ID}/plan-draft` && call.method === "GET") {
        return ok({
          version: 3, basePlanVersionNumber: null, targets: [], targetWeightSum: "0.000000", defaultTolerancePp: "3.000000",
          reportTitle: null, reportSummary: null, thesisMarkdown: "", changeReason: null, updatedAt: "2026-12-21T15:00:00Z",
        });
      }
      if (call.path.startsWith("/instruments")) {
        return ok({ items: [{ id: X, symbol: "KHX", name: "가상종목 X", market: "XKRX", currency: "KRW" }] });
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}`) && call.method === "GET") {
        return ok({ portfolio: portfolio({ currentPlan: null, status: "DRAFT" }), items: FIXTURE_ITEMS, holdings: [], partialView: false, draftVersion: 3 });
      }
      return common(call);
    });
    renderAt(`/portfolios/${PORTFOLIO_ID}/plan`);

    const search = await screen.findByLabelText("종목 추가");
    // 배정된 항목이 있어도 한꺼번에 넣는 버튼은 없다.
    expect(screen.queryByRole("button", { name: /보유 항목/ })).toBeNull();
    fireEvent.change(search, { target: { value: "KHX" } });
    // 검색 중 Enter는 초안을 저장하지 않는다.
    expect(fireEvent.keyDown(search, { key: "Enter" })).toBe(false);
    fireEvent.click(await screen.findByRole("button", { name: /가상종목 X \(KHX\)/ }));
    fireEvent.click(screen.getByRole("button", { name: "현금 (KRW) 추가" }));

    expect(screen.getByLabelText("가상종목 X (KHX) 목표 비중").parentElement).toHaveTextContent(/^%$/);
    expect(screen.getByLabelText("현금 (KRW) 허용 이탈폭").parentElement).toHaveTextContent(/^%p$/);
    expect(screen.getByLabelText(/기본 허용 이탈폭/)).toHaveValue("3");
    expect(screen.getByRole("button", { name: "현금 (KRW) 추가" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "현금 (USD) 추가" })).toBeEnabled();
    expect(calls.filter((call) => call.method !== "GET")).toEqual([]);
  });

  it("초안 미리보기는 서버에 저장하지 않고 '초안 미리보기'로 표시한다", async () => {
    const draft = {
      version: 3,
      basePlanVersionNumber: null,
      targets: [],
      targetWeightSum: "0.000000",
      defaultTolerancePp: "3.000000",
      reportTitle: null,
      reportSummary: null,
      thesisMarkdown: "## 투자 목적\n",
      changeReason: null,
      updatedAt: "2026-12-21T15:00:00Z",
    };
    const { calls } = stubApi((call) => {
      if (call.path === `/portfolios/${PORTFOLIO_ID}/plan-draft` && call.method === "GET") {
        return ok(draft);
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}`) && call.method === "GET") {
        return ok({ portfolio: portfolio({ currentPlan: null, status: "DRAFT" }), items: [], holdings: [], partialView: false, draftVersion: 3 });
      }
      return common(call);
    });
    renderAt(`/portfolios/${PORTFOLIO_ID}/plan`);

    fireEvent.change(await screen.findByLabelText(/리포트 제목/), { target: { value: "저장하지 않은 제목" } });
    fireEvent.change(screen.getByLabelText(/본문/), { target: { value: "## 새 가설\n아직 저장 전\n\n### 세부\n" } });
    fireEvent.click(screen.getByRole("tab", { name: "리포트 미리보기" }));

    expect(await screen.findByText("초안 미리보기 — 발행되지 않음")).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "저장하지 않은 제목" })).toBeInTheDocument();
    // 목차도 편집 중인 내용으로 이 브라우저에서 만든다.
    const toc = screen.getByRole("navigation", { name: "목차" });
    expect(within(toc).getByRole("link", { name: "새 가설" })).toHaveAttribute("href", "#sec-1");
    expect(within(toc).getByRole("link", { name: "세부" })).toHaveAttribute("href", "#sec-2");
    // 버전 번호·발행 시각 자리에 '초안'.
    expect(screen.getAllByText("초안").length).toBeGreaterThanOrEqual(2);
    // 서버로 간 변경 요청이 없다.
    expect(calls.filter((call) => call.method !== "GET")).toEqual([]);
  });
});

describe("리포트 목록 (S16)", () => {
  function reportItem(index: number) {
    return {
      reportId: `report-${index}`,
      portfolioId: PORTFOLIO_ID,
      portfolioName: "장기 성장",
      title: `리포트 ${index}`,
      summary: null,
      tags: [{ tagId: "tag-1", name: "분석" }],
      instruments: [],
      latestRevisionNumber: index === 3 ? null : 2,
      latestPublishedAt: index === 3 ? null : "2026-12-18T00:00:00Z",
      planVersionNumberAtPublish: index === 3 ? null : 1,
      hasUnpublishedDraft: index === 2,
      status: "ACTIVE",
      updatedAt: "2026-12-18T00:00:00Z",
      version: 0,
    };
  }

  it("필터·정렬·쪽 위치를 주소에 남기고, 조건을 바꾸면 첫 쪽으로 돌아간다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}/reports`)) {
        const query = new URLSearchParams(call.path.split("?")[1] ?? "");
        const first = !query.has("cursor");
        return ok({
          pinned: first ? { portfolioId: PORTFOLIO_ID, versionNumber: 1, title: "장기 성장 계획", summary: null, effectiveFrom: "2026-12-21T15:00:00Z", readingMinutes: 3 } : null,
          items: first ? [reportItem(1), reportItem(2), reportItem(3)] : [reportItem(4)],
          nextCursor: first ? "cursor-next" : null,
          prevCursor: first ? null : "cursor-prev",
        });
      }
      if (call.path.startsWith(`/portfolios/${PORTFOLIO_ID}`)) {
        return ok({ portfolio: portfolio(), items: [], holdings: [], partialView: false, draftVersion: 1 });
      }
      return common(call);
    });
    const router = renderAt(`/portfolios/${PORTFOLIO_ID}/reports`);
    const listCalls = () =>
      calls.filter((call) => call.path.startsWith(`/portfolios/${PORTFOLIO_ID}/reports`)).map((call) => call.path.split("?")[1] ?? "");

    // 맨 위 고정 카드와 목록.
    expect(await screen.findByRole("region", { name: "투자 논리 리포트" })).toHaveTextContent("장기 성장 계획");
    const list = screen.getByRole("region", { name: "리포트 목록" });
    expect(within(list).getByRole("row", { name: /리포트 2/ })).toHaveTextContent("초안 있음");
    expect(within(list).getByRole("row", { name: /리포트 3/ })).toHaveTextContent("(발행 전)");
    expect(within(list).getByRole("button", { name: "‹ 이전" })).toBeDisabled();

    // 다음 쪽: cursor가 주소와 요청에 실린다.
    fireEvent.click(within(list).getByRole("button", { name: "다음 ›" }));
    await waitFor(() => expect(router.state.location.search).toBe("?cursor=cursor-next"));
    expect(await within(list).findByRole("row", { name: /리포트 4/ })).toBeInTheDocument();
    expect(listCalls()).toContain("cursor=cursor-next");
    // 첫 쪽이 아니면 고정 카드는 없다.
    expect(screen.queryByRole("region", { name: "투자 논리 리포트" })).toBeNull();

    // 정렬을 바꾸면 cursor가 지워지고 첫 쪽으로 간다.
    fireEvent.change(within(list).getByLabelText("정렬"), { target: { value: "title" } });
    await waitFor(() => expect(router.state.location.search).toBe("?sort=title"));

    // 태그 칩을 누르면 그 태그로 거른 목록이 된다. 쿼리 이름은 API와 같다.
    fireEvent.click((await within(list).findAllByRole("button", { name: "#분석" }))[0] as HTMLElement);
    await waitFor(() => expect(router.state.location.search).toBe("?tag=tag-1&sort=title"));
    await waitFor(() => expect(listCalls()).toContain("tag=tag-1&sort=title"));

    // 태그를 하나 더 고르고 조건을 '하나라도 포함'으로 바꾼다.
    fireEvent.change(within(list).getByLabelText("태그 필터 추가"), { target: { value: "tag-2" } });
    await waitFor(() => expect(router.state.location.search).toBe("?tag=tag-1&tag=tag-2&sort=title"));
    fireEvent.change(await within(list).findByLabelText("태그 조건"), { target: { value: "ANY" } });
    await waitFor(() => expect(router.state.location.search).toBe("?tag=tag-1&tag=tag-2&tagMatch=ANY&sort=title"));
    await waitFor(() => expect(listCalls()).toContain("tag=tag-1&tag=tag-2&tagMatch=ANY&sort=title"));

    // 필터 지우기.
    fireEvent.click(within(list).getByRole("button", { name: "필터 지우기" }));
    await waitFor(() => expect(router.state.location.search).toBe("?sort=title"));
  });
});
