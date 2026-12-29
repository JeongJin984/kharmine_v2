import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { routes } from "../../app/routes";
import { type RecordedCall, apiError, ok, stubApi } from "../../test/fakeApi";

const ME = {
  id: "u-1", email: "jay@example.com", nickname: "제이", accountStatus: "ACTIVE", communityRestrictedUntil: null,
  permissions: [], version: 1,
};
const STOCK = { instrumentId: "i-1", symbol: "005930", name: "삼성전자", market: "XKRX" };
const SHARED = {
  reportId: "r-1", title: "남의 반도체 분석", summary: "요약", portfolioName: "남의 성장",
  author: { publicProfileId: "p-2", nickname: "다른이" }, mine: false, tags: ["반도체"], instruments: [STOCK],
  publishedAt: "2026-12-28T00:00:00Z",
};
const MINE = {
  reportId: "r-9", portfolioId: "pf-1", portfolioName: "내 성장", title: "내 분석", summary: null, tags: [], instruments: [],
  latestRevisionNumber: 1, latestPublishedAt: "2026-12-28T00:00:00Z", planVersionNumberAtPublish: null,
  hasUnpublishedDraft: false, status: "ACTIVE", visibility: "PRIVATE", hiddenByOperator: false, updatedAt: "2026-12-28T00:00:00Z", version: 4,
};

function base(call: RecordedCall): Response | undefined {
  if (call.path === "/me") {
    return ok(ME);
  }
  if (call.path === "/market-data/status") {
    return ok({ priceSource: "MOCK", lastUpdatedAt: null, lastFailureAt: null, freshness: "MISSING", pastFxRateDate: null, refreshButtonCooldownSeconds: 30 });
  }
  if (call.path === "/portfolios") {
    return ok({ items: [{ portfolioId: "pf-1", name: "내 성장" }], nextCursor: null });
  }
  if (call.path.startsWith("/report-tags")) {
    return ok({ items: [{ tagId: "t-1", name: "분석", reportCount: 1, version: 0 }], nextCursor: null });
  }
  return undefined;
}

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return router;
}

beforeEach(() => {
  // jsdom에는 대화상자 동작이 없다.
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute("open", "");
  };
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute("open");
  };
});

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("shared reports (S19·S23)", () => {
  it("lists other members' reports without status tabs and searches by tag, title and stock", async () => {
    const api = stubApi((call) =>
      call.path.startsWith("/shared-reports") ? ok({ items: [SHARED], nextCursor: "n1", prevCursor: null }) : base(call),
    );
    const router = renderAt("/reports");

    const row = await screen.findByRole("row", { name: /남의 반도체 분석/ });
    expect(within(row).getByText("다른이")).toBeInTheDocument();
    expect(within(row).queryByText("내 리포트")).not.toBeInTheDocument();
    expect(within(row).getByRole("link", { name: "남의 반도체 분석" })).toHaveAttribute("href", "/reports/r-1");
    expect(screen.queryByRole("tab")).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "다음 ›" }));
    await waitFor(() => expect(router.state.location.search).toBe("?cursor=n1"));
    // 새 검색은 첫 쪽부터다.
    fireEvent.change(screen.getByLabelText("태그 검색"), { target: { value: " 반도체 " } });
    fireEvent.change(screen.getByLabelText("포트폴리오·리포트 제목 검색"), { target: { value: "성장" } });
    fireEvent.submit(screen.getByRole("search", { name: "태그·제목 검색" }));
    const query = `?${new URLSearchParams({ q: "성장", tag: "반도체" })}`;
    await waitFor(() => expect(router.state.location.search).toBe(query));
    fireEvent.click(await screen.findByRole("button", { name: "삼성전자" }));
    await waitFor(() => expect(api.calls.some((call) => call.path === `/shared-reports${query}&instrumentId=i-1`)).toBe(true));
    expect(await screen.findByText(/종목: 삼성전자/)).toBeInTheDocument();
  });

  it("opens the published body and explains when a report is no longer shared", async () => {
    stubApi((call) => {
      if (call.path === "/shared-reports/r-1") {
        return ok({ report: SHARED, bodyMarkdown: "## 결론\n공개 본문", outline: [], readingMinutes: 2 });
      }
      return call.path === "/shared-reports/r-2" ? apiError(404, "RESOURCE_NOT_FOUND", "없음") : base(call);
    });
    const router = renderAt("/reports/r-1");
    expect(await screen.findByRole("heading", { level: 1, name: "남의 반도체 분석" })).toBeInTheDocument();
    expect(screen.getByText("공개 본문")).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "편집" })).not.toBeInTheDocument();

    await router.navigate("/reports/r-2");
    expect(await screen.findByRole("alert")).toHaveTextContent("공개된 리포트가 아니거나 볼 수 없는 리포트입니다.");
  });
});

describe("shared report tag autocomplete (S19)", () => {
  it("offers tags of shared reports and searches as soon as one is picked", async () => {
    stubApi((call) => {
      if (call.path.startsWith("/shared-report-tags")) {
        return ok({ items: [{ name: "반도체", reportCount: 2 }], nextCursor: null });
      }
      return call.path.startsWith("/shared-reports") ? ok({ items: [SHARED], nextCursor: null, prevCursor: null }) : base(call);
    });
    const router = renderAt("/reports");
    fireEvent.focus(await screen.findByRole("combobox", { name: "태그 검색" }));
    fireEvent.mouseDown(await screen.findByRole("option", { name: /#반도체/ }));
    await waitFor(() => expect(router.state.location.search).toBe(`?${new URLSearchParams({ tag: "반도체" })}`));
  });
});

describe("my reports (S22)", () => {
  it("filters by status, tag and portfolio, and shares only after confirming", async () => {
    let visibility = "PRIVATE";
    const api = stubApi((call) => {
      if (call.method === "PATCH") {
        visibility = (call.body as { visibility: string }).visibility;
        return ok({ report: { ...MINE, visibility }, latestRevision: null });
      }
      return call.path.startsWith("/reports") ? ok({ pinned: null, items: [{ ...MINE, visibility }], nextCursor: null, prevCursor: null }) : base(call);
    });
    renderAt("/my/reports");

    expect(await screen.findByRole("tab", { name: "보관됨" })).toBeInTheDocument();
    expect(screen.getByLabelText("태그 필터 추가")).toBeInTheDocument();
    expect(await screen.findByRole("option", { name: "내 성장" })).toBeInTheDocument();
    fireEvent.click(await screen.findByRole("button", { name: "공개" }));
    const dialog = screen.getByRole("dialog");
    expect(dialog).toHaveTextContent("보유 수량·금액");
    expect(api.calls.some((call) => call.method === "PATCH")).toBe(false);
    fireEvent.click(within(dialog).getByRole("button", { name: "공개하기" }));

    expect(await screen.findByRole("button", { name: "비공개로" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "비공개로" }));
    expect(await screen.findByRole("button", { name: "공개" })).toBeInTheDocument();
    expect(api.calls.filter((call) => call.method === "PATCH").map((call) => call.body)).toEqual([
      { visibility: "PUBLIC" },
      { visibility: "PRIVATE" },
    ]);
  });

  it("says when an operator hid the report and offers no way to share it again", async () => {
    stubApi((call) =>
      call.path.startsWith("/reports")
        ? ok({ pinned: null, items: [{ ...MINE, hiddenByOperator: true }], nextCursor: null, prevCursor: null })
        : base(call),
    );
    renderAt("/my/reports");
    expect(await screen.findByText("운영자가 숨김")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "공개" })).not.toBeInTheDocument();
  });
});
