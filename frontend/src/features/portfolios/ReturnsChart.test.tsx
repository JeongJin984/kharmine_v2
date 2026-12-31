import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ok, stubApi } from "../../test/fakeApi";
import { ReturnsChart, eventText, signedAmount, signedPct, signedPp } from "./ReturnsChart";

const ID = "0193f0a0-0000-7000-8000-0000000000a1";

const EVENTS = [
  { type: "BUY", tradeDate: "2026-12-26", symbol: "KHX", name: "가상종목 X", quantity: "10.0000000000", currency: null, amount: null },
  { type: "CASH_IN", tradeDate: "2026-12-28", symbol: null, name: null, quantity: null, currency: "KRW", amount: "1000000.0000000000" },
];

// 기준가(가격 흐름).
const POINTS = [
  { date: "2026-12-28", periodStart: "2026-12-28", returnPct: "0.3333", cumulativeReturnPct: "0.3333", openPct: "0.1000", highPct: "0.9000", lowPct: "-0.4000", events: EVENTS, moreEventCount: 2 },
  { date: "2026-12-29", periodStart: "2026-12-29", returnPct: "-1.5000", cumulativeReturnPct: "-1.1717", openPct: "0.2000", highPct: "0.5000", lowPct: "-2.0000", events: [], moreEventCount: 0 },
];

// 매입가 기준. 12-29에 비싸게 더 사서 수익률은 내려갔지만 수익금은 늘었다.
const OWN_POINTS = [
  { date: "2026-12-28", periodStart: "2026-12-28", returnPct: "50.0000", returnChangePp: "50.0000", profit: "500000.0000", profitChange: "500000.0000", unrealizedProfit: "200000.0000", realizedProfit: "300000.0000", events: EVENTS, moreEventCount: 2 },
  { date: "2026-12-29", periodStart: "2026-12-29", returnPct: "3.4483", returnChangePp: "-46.5517", profit: "540000.0000", profitChange: "40000.0000", unrealizedProfit: "240000.0000", realizedProfit: "300000.0000", events: [], moreEventCount: 0 },
];

function renderChart(extra: Record<string, unknown> = {}) {
  const api = stubApi((call) =>
    call.path.startsWith(`/portfolios/${ID}/returns`)
      ? ok({ interval: "DAY", range: "THREE_MONTHS", market: "ALL", from: "2026-10-01", to: "2026-12-30", points: POINTS, ownPoints: OWN_POINTS, profitCurrency: "KRW", excludedInstrumentCount: 0, priceSource: "LIVE", ...extra })
      : undefined,
  );
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <ReturnsChart portfolioId={ID} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return api;
}

function plot(): HTMLElement {
  const element = document.querySelector(".returns-plot") as HTMLElement;
  element.getBoundingClientRect = () => ({ left: 0, top: 0, width: 1000, height: 336, right: 1000, bottom: 336, x: 0, y: 0, toJSON: () => ({}) });
  return element;
}

afterEach(() => vi.unstubAllGlobals());

describe("AT-133 수익률 그래프", () => {
  it("메모에는 종목과 매수·매도 수량, 입금·출금 금액만 적는다", () => {
    expect(eventText(EVENTS[0] as never)).toBe("가상종목 X 매수 10주");
    expect(eventText(EVENTS[1] as never)).toBe("입금 1,000,000원");
    expect(eventText({ type: "CASH_OUT", tradeDate: "", symbol: null, name: null, quantity: null, currency: "USD", amount: "12.5" })).toBe("출금 12.5 USD");
    expect(signedPct("0.3333")).toBe("+0.33%");
    expect(signedPct("-1.5000")).toBe("-1.5%");
    expect(signedPct("0")).toBe("0%");
    expect(signedPp("-46.5517")).toBe("-46.55%p");
    expect(signedAmount("12000.0000", "KRW")).toBe("+12,000원");
    expect(signedAmount("-2.5", "USD")).toBe("-2.5 USD");
  });

  it("기본은 매입가 기준 수익률이고, 비싸게 더 사면 내려간다고 알린다", async () => {
    renderChart();
    expect(await screen.findByRole("img", { name: "수익률 +3.45%" })).toBeInTheDocument();
    expect(screen.getByLabelText("값")).toHaveValue("RETURN");
    expect(screen.getByText(/비싸게 더 사면 내려갑니다/)).toBeInTheDocument();
    // 캔들형은 기준가에서만 고를 수 있다.
    expect(screen.getByLabelText("모양")).toBeDisabled();
    expect(document.querySelector("polyline.cumulative")).not.toBeNull();
  });

  it("매매·입출금이 있는 날에만 점이 있고, 누르면 메모와 그 날짜의 거래내역 링크가 나온다", async () => {
    renderChart();
    const dot = await screen.findByRole("button", { name: "2026-12-28 매매·입출금 4건" });
    expect(screen.queryByRole("button", { name: /2026-12-29 매매/ })).not.toBeInTheDocument();
    expect(dot).toHaveAttribute("aria-expanded", "false");
    fireEvent.click(dot);
    expect(dot).toHaveAttribute("aria-expanded", "true");

    const memo = screen.getByRole("note");
    expect(within(memo).getByText("가상종목 X 매수 10주")).toBeInTheDocument();
    expect(within(memo).getByText("입금 1,000,000원")).toBeInTheDocument();
    expect(within(memo).getByText("외 2건")).toBeInTheDocument();
    // 휴장일(12-26)의 거래가 붙은 점이므로 그 날부터 거른다.
    expect(within(memo).getByRole("link", { name: /거래내역 보기/ })).toHaveAttribute("href", "/transactions?from=2026-12-26&to=2026-12-28");
  });

  it("일별·주별·월별, 기간, 시장을 바꾸면 그 조건으로 다시 받는다", async () => {
    const { calls } = renderChart();
    await screen.findByRole("img");
    expect(screen.getByRole("tab", { name: "일별" })).toHaveAttribute("aria-selected", "true");
    fireEvent.click(screen.getByRole("tab", { name: "월별" }));
    await waitFor(() => expect(calls.some((call) => call.path.endsWith("returns?interval=MONTH&range=THREE_MONTHS&market=ALL"))).toBe(true));
    fireEvent.change(screen.getByLabelText("기간"), { target: { value: "ONE_YEAR" } });
    await waitFor(() => expect(calls.some((call) => call.path.endsWith("returns?interval=MONTH&range=ONE_YEAR&market=ALL"))).toBe(true));

    expect(screen.getByText(/종합은 국내·미국 장이 모두 끝난 전날까지 표시합니다/)).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("시장"), { target: { value: "KR" } });
    await waitFor(() => expect(calls.some((call) => call.path.endsWith("&market=KR"))).toBe(true));
    expect(screen.getByText(/국장은 국내 종목만으로 계산하고/)).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("시장"), { target: { value: "US" } });
    await waitFor(() => expect(calls.some((call) => call.path.endsWith("&market=US"))).toBe(true));
  });

  it("수익금은 평가 손익과 확정 손익을 더한 금액이고 통화를 밝힌다", async () => {
    const { calls } = renderChart();
    await screen.findByRole("img");
    const before = calls.length;
    fireEvent.change(screen.getByLabelText("값"), { target: { value: "PROFIT" } });
    expect(screen.getByRole("img", { name: "수익금 +540,000원" })).toBeInTheDocument();
    expect(screen.getByText(/수익금은 원화 기준이고, 외화 종목은 지금 환율로 바꿉니다/)).toBeInTheDocument();
    expect(screen.getByText(/지금까지 팔아서 확정한 손익/)).toBeInTheDocument();
    // 같은 응답으로 그린다. 다시 받지 않는다.
    expect(calls.length).toBe(before);

    fireEvent.click(screen.getByRole("button", { name: "표로 보기" }));
    const latest = within(screen.getAllByRole("row")[1]!);
    expect(latest.getByText("+540,000원")).toBeInTheDocument();
    expect(latest.getByText("+40,000원")).toBeInTheDocument();
    expect(latest.getByText("+240,000원")).toBeInTheDocument();
    expect(latest.getByText("+300,000원")).toBeInTheDocument();
  });

  it("기준가를 고르면 가격 흐름을 그리고, 캔들형에서는 시가·고가·저가·종가를 그린다", async () => {
    renderChart();
    await screen.findByRole("img");
    fireEvent.change(screen.getByLabelText("값"), { target: { value: "PRICE" } });
    expect(screen.getByRole("img", { name: "기준가 -1.17%" })).toBeInTheDocument();
    expect(screen.getByText(/입금·출금·매수·매도의 영향을 받지 않습니다/)).toBeInTheDocument();
    expect(screen.getByLabelText("모양")).toBeEnabled();
    expect(document.querySelectorAll("g.candle")).toHaveLength(0);

    fireEvent.change(screen.getByLabelText("모양"), { target: { value: "CANDLE" } });
    expect(document.querySelector("polyline.cumulative")).toBeNull();
    const candles = document.querySelectorAll("g.candle");
    expect(candles).toHaveLength(2);
    // 첫 봉은 시가 0.1 → 종가 0.33으로 올랐고, 둘째 봉은 0.2 → −1.17로 내렸다.
    expect(candles[0]).toHaveClass("up");
    expect(candles[1]).toHaveClass("down");
    expect(screen.getByText(/종목별 고가·저가를 합친 값이라/)).toBeInTheDocument();

    // 수익률로 돌아가면 선으로 그린다.
    fireEvent.change(screen.getByLabelText("값"), { target: { value: "RETURN" } });
    expect(document.querySelectorAll("g.candle")).toHaveLength(0);
  });

  it("그래프 위에서 커서를 움직이면 그 날짜의 값을 적은 메모가 따라다닌다", async () => {
    renderChart();
    await screen.findByRole("img");
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    // 왼쪽 절반은 첫 점(12-28), 오른쪽 절반은 둘째 점(12-29)이다.
    fireEvent.mouseMove(plot(), { clientX: 200, clientY: 100 });
    let tip = screen.getByRole("tooltip");
    expect(tip).toHaveTextContent("2026-12-28");
    expect(tip).toHaveTextContent("수익률 +50%");
    expect(tip).toHaveTextContent("기간 변화 +50%p");
    expect(tip).toHaveTextContent("가상종목 X 매수 10주");
    expect(tip.style.left).toBe("214px");
    expect(tip.style.top).toBe("114px");

    fireEvent.mouseMove(plot(), { clientX: 800, clientY: 150 });
    tip = screen.getByRole("tooltip");
    expect(tip).toHaveTextContent("2026-12-29");
    expect(tip).toHaveTextContent("수익률 +3.45%");
    expect(tip).toHaveTextContent("기간 변화 -46.55%p");

    fireEvent.mouseLeave(plot());
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("수익금 메모에는 평가 손익과 확정 손익이 함께 나온다", async () => {
    renderChart();
    await screen.findByRole("img");
    fireEvent.change(screen.getByLabelText("값"), { target: { value: "PROFIT" } });
    fireEvent.mouseMove(plot(), { clientX: 800, clientY: 100 });
    const tip = screen.getByRole("tooltip");
    expect(tip).toHaveTextContent("수익금 +540,000원");
    expect(tip).toHaveTextContent("평가 손익 +240,000원");
    expect(tip).toHaveTextContent("확정 손익 +300,000원");
    expect(tip).toHaveTextContent("기간 변화 +40,000원");
  });

  it("메모 때문에 그래프에 스크롤이 생기지 않는다: 아래쪽·오른쪽에서는 커서의 반대편에 둔다", async () => {
    renderChart();
    await screen.findByRole("img");
    // 스크롤을 만드는 감싸는 상자가 없다.
    expect(document.querySelector(".returns-scroll")).toBeNull();

    // 아래쪽(막대 영역): 위로 띄운다. top을 쓰지 않는다.
    fireEvent.mouseMove(plot(), { clientX: 200, clientY: 300 });
    let tip = screen.getByRole("tooltip");
    expect(tip.style.top).toBe("");
    expect(tip.style.bottom).toBe("calc(100% - 286px)");
    expect(tip.style.left).toBe("214px");

    // 오른쪽 아래: 왼쪽 위로 띄운다.
    fireEvent.mouseMove(plot(), { clientX: 900, clientY: 300 });
    tip = screen.getByRole("tooltip");
    expect(tip.style.left).toBe("");
    expect(tip.style.right).toBe("calc(100% - 886px)");
    expect(tip.style.bottom).toBe("calc(100% - 286px)");
  });

  it("점이 없으면 이유를 알리고, 모의 종가와 뺀 종목 수를 밝힌다", async () => {
    renderChart({ points: [], ownPoints: [], priceSource: null });
    expect(await screen.findByText(/아직 그릴 수익률이 없습니다/)).toBeInTheDocument();
    expect(screen.queryByRole("img")).not.toBeInTheDocument();
    vi.unstubAllGlobals();
    document.body.innerHTML = "";

    // 산 단가를 몰라 매입가 기준 값이 없으면 기준가로 보라고 안내한다.
    renderChart({ ownPoints: [], priceSource: "MOCK", excludedInstrumentCount: 2 });
    expect(await screen.findByText(/산 단가를 아는 보유분이 없어/)).toBeInTheDocument();
    expect(screen.getByText("모의 종가")).toBeInTheDocument();
    expect(screen.getByText(/종목 2개는 빼고 계산했습니다/)).toBeInTheDocument();
  });
});
