import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { MarketBar } from "./MarketBar";

function open(pastFxRateDate: string | null) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input instanceof Request ? input.url : input);
      const data = url.includes("/market-data/status")
        ? { priceSource: "LIVE", lastUpdatedAt: "2026-12-27T03:00:00Z", lastFailureAt: null, freshness: "FRESH", pastFxRateDate, refreshButtonCooldownSeconds: 30 }
        : { refreshId: "r-1", status: "DONE", targetCount: 0, updatedCount: 0, failedCount: 0, skippedCount: 0, token: "t", headerName: "X-CSRF-TOKEN" };
      return new Response(JSON.stringify({ data, meta: { requestId: "q" } }), { status: 200, headers: { "Content-Type": "application/json" } });
    }),
  );
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MarketBar scope="ASSETS" />
    </QueryClientProvider>,
  );
}

afterEach(() => vi.unstubAllGlobals());

it("shows the rate as current but says which day it was published", async () => {
  open("2026-12-24");
  expect(await screen.findByText("시세: 최신")).toBeInTheDocument();
  expect(screen.getByText(/환율은 2026\. 12\. 24\. 고시 기준/)).toBeInTheDocument();
});

it("says nothing when today's rate is used", async () => {
  open(null);
  expect(await screen.findByText("시세: 최신")).toBeInTheDocument();
  expect(screen.queryByText(/고시 기준/)).not.toBeInTheDocument();
});
