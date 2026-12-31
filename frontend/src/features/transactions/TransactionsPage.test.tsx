import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ok, stubApi } from "../../test/fakeApi";
import { TransactionsPage } from "./TransactionsPage";

afterEach(() => vi.unstubAllGlobals());

describe("AT-133 거래내역 날짜 링크", () => {
  it("주소의 from·to로 기간을 채우고, 종료일 그날까지 조회한다", async () => {
    const { calls } = stubApi(() => ok({ items: [], nextCursor: null }));
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={["/transactions?from=2026-12-26&to=2026-12-31&accountId=x"]}>
          <TransactionsPage />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    expect(screen.getByLabelText("시작일")).toHaveValue("2026-12-26");
    expect(screen.getByLabelText("종료일")).toHaveValue("2026-12-31");
    // 서버의 to는 그날을 포함하지 않으므로 하루 뒤(해가 넘어가도)로 보낸다.
    await waitFor(() =>
      expect(calls.some((call) => call.path.startsWith("/transactions?") && call.path.includes("from=2026-12-26") && call.path.includes("to=2027-01-01"))).toBe(true),
    );
  });

  it("날짜 모양이 아닌 값은 무시한다", () => {
    stubApi(() => ok({ items: [], nextCursor: null }));
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter initialEntries={["/transactions?from=<script>&to=2026-13"]}>
          <TransactionsPage />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    expect(screen.getByLabelText("시작일")).toHaveValue("");
    expect(screen.getByLabelText("종료일")).toHaveValue("");
  });
});
