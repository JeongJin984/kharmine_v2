import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { routes } from "../../app/routes";
import { type RecordedCall, ok, stubApi } from "../../test/fakeApi";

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

const BADGES = [
  { code: "HIGH_WEIGHT_DECLARED", text: "고비중(본인 입력 기준)", tooltip: "본인 입력 기준, 확인되지 않음", calculatedAt: "2026-12-21T15:05:00Z", demo: true },
  { code: "HOLDING_DECLARED", text: "보유 중(본인 입력)", tooltip: "본인 입력 기준, 확인되지 않음", calculatedAt: "2026-12-21T15:05:00Z", demo: false },
];

function post(overrides: Record<string, unknown> = {}) {
  return {
    postId: "post-1",
    tags: ["투자 논리"],
    instrument: { instrumentId: "inst-x", symbol: "KHX", name: "가상종목 X" },
    title: "X 이야기",
    bodyMarkdown: "본문입니다.\n\n<script>window.__community_xss = true</script>\n\n[나쁜 링크](javascript:alert(1))",
    status: "VISIBLE",
    author: { publicProfileId: "profile-a", nickname: "가람" },
    badges: BADGES,
    commentCount: 1,
    createdAt: "2026-12-21T10:02:00Z",
    editedAt: "2026-12-21T11:00:00Z",
    mine: false,
    blockedAuthor: false,
    version: 1,
    ...overrides,
  };
}

function me(restrictedUntil: string | null) {
  return (call: RecordedCall): Response | undefined => {
    if (call.path === "/me") {
      return ok({ id: "u-1", email: "jay@example.com", nickname: "제이", accountStatus: "ACTIVE", communityRestrictedUntil: restrictedUntil, permissions: [], version: 1 });
    }
    if (call.path === "/market-data/status") {
      return ok({ priceSource: "MOCK", lastUpdatedAt: null, lastFailureAt: null, freshness: "FRESH", pastFxRateDate: null, refreshButtonCooldownSeconds: 30 });
    }
    return undefined;
  };
}

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("커뮤니티 (S11·S12)", () => {
  it("라벨에 '본인 입력'과 데모 표시를 항상 붙이고 본문의 HTML을 실행하지 않는다", async () => {
    const { calls } = stubApi((call) => {
      if (call.path === "/posts/post-1") {
        return ok(post());
      }
      if (call.path.startsWith("/posts/post-1/comments")) {
        return ok({
          items: [
            { commentId: "c-1", postId: "post-1", parentCommentId: null, bodyMarkdown: null, status: "DELETED", author: null, badges: [], createdAt: "2026-12-21T10:05:00Z", editedAt: null, mine: false, blockedAuthor: false, version: 1 },
            { commentId: "c-2", postId: "post-1", parentCommentId: "c-1", bodyMarkdown: "답글입니다", status: "VISIBLE", author: { publicProfileId: "profile-b", nickname: "솔빛" }, badges: [BADGES[1]], createdAt: "2026-12-21T10:06:00Z", editedAt: null, mine: true, blockedAuthor: false, version: 0 },
          ],
          nextCursor: null,
        });
      }
      return me(null)(call);
    });
    renderAt("/community/posts/post-1");

    expect(await screen.findByRole("heading", { level: 1, name: "X 이야기" })).toBeInTheDocument();
    const article = screen.getByRole("article");
    // 문구는 서버가 준 그대로, 모의 시세로 계산한 고비중에는 데모 표시.
    expect(within(article).getByText(/고비중\(본인 입력 기준\) · 데모/)).toBeInTheDocument();
    expect(within(article).getByText(/^보유 중\(본인 입력\)/)).toBeInTheDocument();
    expect(within(article).getAllByText(/본인 입력 기준, 확인되지 않음/).length).toBeGreaterThanOrEqual(2);
    expect(within(article).getByText(/서비스가 보유를 확인한 것이 아닙니다/)).toBeInTheDocument();
    expect(article.textContent).not.toMatch(/인증|대주주/);
    expect(within(article).getByText(/수정됨/)).toBeInTheDocument();
    // 본문은 안전하게 그린다.
    expect(document.querySelector("script")).toBeNull();
    expect((window as unknown as { __community_xss?: boolean }).__community_xss).toBeUndefined();
    expect(screen.queryByRole("link", { name: "나쁜 링크" })).toBeNull();
    // 남의 글에는 수정·삭제가 없고 신고·차단이 있다.
    expect(within(article).queryByRole("button", { name: "수정" })).toBeNull();
    expect(within(article).queryByRole("button", { name: "삭제" })).toBeNull();
    expect(within(article).getByRole("button", { name: "신고" })).toBeInTheDocument();
    expect(within(article).getByRole("button", { name: "작성자 차단" })).toBeInTheDocument();

    // 삭제된 댓글은 자리만 남고, 그 답글은 보인다.
    const comments = screen.getByRole("region", { name: "댓글" });
    expect(await within(comments).findByText("삭제된 댓글입니다.")).toBeInTheDocument();
    expect(within(comments).getByText("답글입니다")).toBeInTheDocument();
    expect(within(comments).getByText(/^보유 중\(본인 입력\)/)).toBeInTheDocument();

    // 신고: 대상·사유를 그대로 보낸다.
    fireEvent.click(within(article).getByRole("button", { name: "신고" }));
    const dialog = screen.getByRole("dialog", { name: "신고" });
    fireEvent.click(within(dialog).getByLabelText("개인정보 노출"));
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = typeof input === "string" ? input : input.toString();
        calls.push({ method: (init?.method ?? "GET").toUpperCase(), path: url.replace(/^\/api\/v1/, ""), body: typeof init?.body === "string" ? (JSON.parse(init.body) as unknown) : undefined, headers: new Headers(init?.headers) });
        if (url.endsWith("/csrf-token")) {
          return ok({ token: "csrf-1", headerName: "X-CSRF-TOKEN" });
        }
        return ok({ reportId: "r-1", status: "OPEN" }, 201);
      }),
    );
    fireEvent.click(within(dialog).getByRole("button", { name: "신고" }));
    expect(await screen.findByText("신고를 접수했습니다.")).toBeInTheDocument();
    expect(calls.find((call) => call.path === "/community-reports")?.body).toEqual({
      targetType: "POST",
      targetId: "post-1",
      reasonCode: "PERSONAL_INFO",
    });
  });

  it("차단한 사용자의 글은 내용 없이 안내만 보여 준다", async () => {
    stubApi((call) => (call.path === "/posts/post-1" ? ok(post({ title: null, bodyMarkdown: null, badges: [], blockedAuthor: true })) : me(null)(call)));
    renderAt("/community/posts/post-1");

    expect(await screen.findByText(/차단한 사용자의 글입니다/)).toBeInTheDocument();
    expect(screen.queryByRole("article")).toBeNull();
  });

  it("커뮤니티 제한 중에는 쓰기 대신 제한 안내를 보여 준다", async () => {
    stubApi((call) => {
      if (call.path.startsWith("/posts")) {
        return ok({ items: [post({ bodyMarkdown: null })], nextCursor: null });
      }
      return me("2099-12-31T00:00:00Z")(call);
    });
    renderAt("/community");

    expect(await screen.findByRole("row", { name: /X 이야기/ })).toHaveTextContent("고비중(본인 입력 기준) · 데모");
    await waitFor(() => expect(screen.getByText(/글·댓글 작성이 제한됩니다/)).toBeInTheDocument());
    expect(screen.queryByRole("link", { name: "글쓰기" })).toBeNull();
    expect(screen.getByText(/삭제·신고·차단은 할 수 있습니다/)).toBeInTheDocument();
  });

  it("태그를 자동 완성으로 골라 바로 거르고, 고르지 않으면 적은 글자로 찾는다", async () => {
    const api = stubApi((call) => {
      if (call.path.startsWith("/post-tags")) {
        return ok({ items: [{ name: "투자 논리", postCount: 3 }, { name: "투자 일기", postCount: 1 }], nextCursor: null });
      }
      return call.path.startsWith("/posts") ? ok({ items: [post({ bodyMarkdown: null })], nextCursor: null }) : me(null)(call);
    });
    const router = renderAt("/community");
    const input = await screen.findByRole("combobox", { name: "태그 검색" });
    expect(screen.queryByRole("tab")).toBeNull();
    expect(screen.queryByRole("listbox")).toBeNull();

    fireEvent.focus(input);
    fireEvent.change(input, { target: { value: "투자" } });
    expect(await screen.findByRole("option", { name: /#투자 일기/ })).toBeInTheDocument();
    expect(api.calls.some((call) => call.path === `/post-tags?q=${encodeURIComponent("투자")}`)).toBe(true);
    fireEvent.keyDown(input, { key: "ArrowDown" });
    fireEvent.keyDown(input, { key: "ArrowDown" });
    expect(screen.getByRole("option", { name: /#투자 일기/ })).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(input, { key: "Enter" });
    await waitFor(() => expect(router.state.location.search).toBe(`?${new URLSearchParams({ tag: "투자 일기" })}`));
    expect(screen.getByRole("combobox", { name: "태그 검색" })).toHaveValue("투자 일기");

    fireEvent.change(screen.getByRole("combobox", { name: "태그 검색" }), { target: { value: "논리" } });
    fireEvent.submit(screen.getByRole("search", { name: "태그·글 검색" }));
    await waitFor(() => expect(router.state.location.search).toBe(`?${new URLSearchParams({ tag: "논리" })}`));
    fireEvent.click(await screen.findByRole("button", { name: "#투자 논리" }));
    await waitFor(() => expect(router.state.location.search).toBe(`?${new URLSearchParams({ tag: "투자 논리" })}`));
  });

  it("글을 쓸 때 태그와 종목은 선택이고 태그는 직접 적는다", async () => {
    const api = stubApi((call) => {
      if (call.method === "POST" && call.path === "/posts") {
        return ok(post({ mine: true }), 201);
      }
      return call.path.startsWith("/posts/post-1/comments") ? ok({ items: [], nextCursor: null }) : call.path === "/posts/post-1" ? ok(post()) : me(null)(call);
    });
    renderAt("/community/new");
    const tag = await screen.findByLabelText(/^태그 \(/);
    expect(screen.queryByRole("button", { name: /태그 붙이기/ })).toBeNull();
    fireEvent.change(tag, { target: { value: "투자 논리" } });
    fireEvent.keyDown(tag, { key: "Enter" });
    fireEvent.change(screen.getByLabelText("제목 (1~120자)"), { target: { value: "제목" } });
    fireEvent.change(screen.getByLabelText(/본문/), { target: { value: "본문" } });
    fireEvent.click(screen.getByRole("button", { name: "게시" }));
    await waitFor(() =>
      expect(api.calls.find((call) => call.method === "POST" && call.path === "/posts")?.body).toEqual({
        tags: ["투자 논리"],
        instrumentId: null,
        title: "제목",
        bodyMarkdown: "본문",
      }),
    );
  });
});
