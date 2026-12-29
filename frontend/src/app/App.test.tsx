import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, describe, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../api/client";
import { type RecordedCall, apiError, ok, stubApi } from "../test/fakeApi";
import { routes } from "./routes";

const ME = {
  id: "0193f0a0-0000-7000-8000-000000000001",
  email: "jay@example.com",
  nickname: "제이",
  accountStatus: "ACTIVE",
  communityRestrictedUntil: null,
  permissions: ["account:read:own"],
  version: 3,
};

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

const SUMMARY = {
  totalValueKrw: null,
  knownValueKrw: "1000000.0000000000",
  calculationStatus: "INCOMPLETE",
  freshness: "MISSING",
  priceSource: "MOCK",
  unknownAssetSlotIds: ["slot-1"],
};

/** 로그인한 사용자의 첫 화면이 부르는 API들의 기본 응답. */
function signedInHome(call: RecordedCall): Response | undefined {
  if (call.path === "/me") {
    return ok(ME);
  }
  if (call.path === "/market-data/status") {
    return ok({ priceSource: "MOCK", lastUpdatedAt: null, lastFailureAt: null, freshness: "MISSING", pastFxRateDate: null, refreshButtonCooldownSeconds: 30 });
  }
  if (call.method === "POST" && call.path === "/market-data/refreshes") {
    return ok({ refreshId: "r-1", status: "DONE", targetCount: 0, updatedCount: 0, failedCount: 0, skippedCount: 0 }, 202);
  }
  if (call.path.startsWith("/assets")) {
    return ok({ view: "ACCOUNT", valuedAt: "2026-12-21T15:05:00Z", items: [], instruments: [], filteredSubtotal: SUMMARY, unfilteredSummary: SUMMARY });
  }
  if (call.path === "/portfolios") {
    return ok({ items: [], nextCursor: null });
  }
  if (call.path.startsWith("/accounts")) {
    return ok({ items: [], nextCursor: null });
  }
  return undefined;
}

const notSignedIn = (call: RecordedCall) =>
  call.path === "/me" ? apiError(401, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다.") : undefined;

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
  window.history.replaceState(null, "", "/");
});

describe("navigation", () => {
  it("sends a visitor who is not signed in to the login page", async () => {
    stubApi(notSignedIn);
    const router = renderAt("/");

    expect(await screen.findByRole("heading", { name: "로그인" })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/login");
  });

  it("shows the home page with the nickname when signed in", async () => {
    const api = stubApi(signedInHome);
    renderAt("/");

    expect(await screen.findByRole("heading", { name: "제이 님, 환영합니다" })).toBeInTheDocument();
    // 보안 설정·내 리포트·로그아웃은 프로필 메뉴 안에 있다. Esc로 닫힌다.
    expect(screen.queryByRole("button", { name: "로그아웃" })).not.toBeInTheDocument();
    const profile = screen.getByRole("button", { name: "제이 님" });
    fireEvent.click(profile);
    const menu = screen.getByRole("navigation", { name: "프로필 메뉴" });
    expect(within(menu).getByRole("link", { name: "내 리포트" })).toHaveAttribute("href", "/my/reports");
    expect(within(menu).getByRole("link", { name: "보안 설정" })).toHaveAttribute("href", "/settings/security");
    expect(within(menu).getByRole("button", { name: "로그아웃" })).toBeInTheDocument();
    fireEvent.keyDown(menu, { key: "Escape" });
    expect(screen.queryByRole("navigation", { name: "프로필 메뉴" })).not.toBeInTheDocument();
    expect(profile).toHaveAttribute("aria-expanded", "false");
    // 모의 시세 환경에서는 데모 배너가 항상 보인다.
    expect(await screen.findByText("데모 시세 — 실제 가격이 아닙니다")).toBeInTheDocument();
    // 가격이 없으면 0원이 아니라 "계산 불가"와 확인된 금액만 보여 준다.
    expect((await screen.findAllByText(/계산 불가/)).length).toBeGreaterThan(0);
    expect(screen.getByText(/확인된 금액 1,000,000원/)).toBeInTheDocument();
    expect(screen.queryByText(/^0원$/)).not.toBeInTheDocument();
    // 화면을 열 때 이 화면 범위의 시세 갱신을 요청한다.
    await waitFor(() =>
      expect(api.calls.find((call) => call.path === "/market-data/refreshes")?.body).toEqual({
        scope: "DASHBOARD",
        trigger: "PAGE_OPEN",
      }),
    );
  });

  it("guides a new user to their first account without empty ratios", async () => {
    stubApi((call) => {
      if (call.path === "/assets") {
        const empty = { ...SUMMARY, totalValueKrw: "0", calculationStatus: "ZERO_VALUE", unknownAssetSlotIds: [] };
        return ok({ items: [], instruments: [], unfilteredSummary: empty });
      }
      return signedInHome(call);
    });
    renderAt("/");

    expect(await screen.findByRole("heading", { name: "아직 계좌가 없습니다" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /계좌 만들기/ })).toHaveAttribute("href", "/accounts");
    expect(screen.queryByRole("region", { name: "전체 자산 요약" })).not.toBeInTheDocument();
  });

  it("shows a not-found page with a way back for unknown paths", async () => {
    stubApi(notSignedIn);
    renderAt("/no-such-page");

    expect(await screen.findByRole("heading", { name: "페이지를 찾을 수 없습니다" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "처음으로 돌아가기" })).toHaveAttribute("href", "/");
  });

  it("marks the current menu item", async () => {
    stubApi(signedInHome);
    renderAt("/assets");

    const menu = await screen.findByRole("navigation", { name: "주 메뉴" });
    await waitFor(() => expect(within(menu).getByRole("link", { name: "자산" })).toHaveAttribute("aria-current", "page"));
    expect(menu.querySelectorAll('[aria-current="page"]')).toHaveLength(1);
  });

  it("sends the header stock search to the assets page and filters by the chosen stock", async () => {
    const INSTRUMENT = {
      id: "0193f0a0-0000-7000-8000-0000000000a1",
      market: "KRX",
      symbol: "005930",
      name: "삼성전자",
      currency: "KRW",
      assetType: "STOCK",
      fractionalAllowed: false,
    };
    const api = stubApi((call) => {
      if (call.path.startsWith("/instruments")) {
        return ok({ items: [INSTRUMENT], nextCursor: null });
      }
      return signedInHome(call);
    });
    const router = renderAt("/");

    const search = await screen.findByRole("searchbox", { name: "종목 검색" });
    fireEvent.change(search, { target: { value: "삼성" } });
    fireEvent.click(within(screen.getByRole("search")).getByRole("button", { name: "검색" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/assets"));
    expect(router.state.location.search).toBe(`?q=${encodeURIComponent("삼성")}`);
    fireEvent.click(await screen.findByRole("button", { name: /삼성전자 \(005930/ }));

    await waitFor(() =>
      expect(api.calls.some((call) => call.path.startsWith("/assets") && call.path.includes(`instrumentId=${INSTRUMENT.id}`))).toBe(true),
    );
    expect(router.state.location.search).toBe(`?instrumentId=${INSTRUMENT.id}`);
    expect(await screen.findByRole("button", { name: "종목 필터 빼기" })).toBeInTheDocument();
    expect(screen.getByText(/필터 소계/)).toBeInTheDocument();
  });
});

describe("login", () => {
  it("shows the server's failure message and stays on the page", async () => {
    const api = stubApi((call) => {
      if (call.path === "/me") {
        return apiError(401, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다.");
      }
      if (call.method === "POST" && call.path === "/sessions") {
        return apiError(401, "INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다.");
      }
      return undefined;
    });
    const router = renderAt("/login");

    fireEvent.change(await screen.findByLabelText("이메일"), { target: { value: "jay@example.com" } });
    fireEvent.change(screen.getByLabelText("비밀번호"), { target: { value: "wrong password 123" } });
    fireEvent.click(screen.getByRole("button", { name: "로그인" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("이메일 또는 비밀번호가 올바르지 않습니다.");
    expect(router.state.location.pathname).toBe("/login");
    const login = api.calls.find((call) => call.path === "/sessions");
    expect(login?.body).toEqual({ email: "jay@example.com", password: "wrong password 123" });
    expect(login?.headers.get("X-CSRF-TOKEN")).toBe("csrf-1");
  });

  it("goes to the home page after a successful login", async () => {
    let signedIn = false;
    stubApi((call) => {
      if (call.path === "/me") {
        return signedIn ? ok(ME) : apiError(401, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다.");
      }
      if (signedIn && call.path !== "/sessions") {
        const response = signedInHome(call);
        if (response) {
          return response;
        }
      }
      if (call.method === "POST" && call.path === "/sessions") {
        signedIn = true;
        return ok({ userId: ME.id, nickname: ME.nickname }, 201);
      }
      return undefined;
    });
    const router = renderAt("/login");

    fireEvent.change(await screen.findByLabelText("이메일"), { target: { value: "jay@example.com" } });
    fireEvent.change(screen.getByLabelText("비밀번호"), { target: { value: "correct horse battery staple" } });
    fireEvent.click(screen.getByRole("button", { name: "로그인" }));

    expect(await screen.findByRole("heading", { name: "제이 님, 환영합니다" })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/");
  });
});

describe("sign-up", () => {
  it("explains a password mismatch without calling the server", async () => {
    const api = stubApi(() => undefined);
    renderAt("/signup");

    fireEvent.change(screen.getByLabelText("이메일"), { target: { value: "new@example.com" } });
    fireEvent.change(screen.getByLabelText("비밀번호"), { target: { value: "correct horse battery" } });
    fireEvent.change(screen.getByLabelText("비밀번호 확인"), { target: { value: "correct horse batteri" } });
    fireEvent.change(screen.getByLabelText("닉네임"), { target: { value: "새회원" } });
    fireEvent.click(screen.getByRole("button", { name: "가입하고 확인 메일 받기" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("비밀번호 확인이 일치하지 않습니다.");
    expect(api.calls).toHaveLength(0);
  });

  it("submits and moves on to the email confirmation notice", async () => {
    const api = stubApi((call) =>
      call.method === "POST" && call.path === "/users" ? ok({ accountStatus: "PENDING_VERIFICATION" }, 201) : undefined,
    );
    const router = renderAt("/signup");

    fireEvent.change(screen.getByLabelText("이메일"), { target: { value: "new@example.com" } });
    fireEvent.change(screen.getByLabelText("비밀번호"), { target: { value: "correct horse battery" } });
    fireEvent.change(screen.getByLabelText("비밀번호 확인"), { target: { value: "correct horse battery" } });
    fireEvent.change(screen.getByLabelText("닉네임"), { target: { value: "새회원" } });
    fireEvent.click(screen.getByRole("button", { name: "가입하고 확인 메일 받기" }));

    expect(await screen.findByText(/확인 메일을 보냈습니다/)).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/verify-email");
    expect(api.calls.find((call) => call.path === "/users")?.body).toEqual({
      email: "new@example.com",
      password: "correct horse battery",
      nickname: "새회원",
    });
  });
});

describe("email link", () => {
  it("verifies with the token from the address and removes it from the address at once", async () => {
    window.history.replaceState(null, "", "/verify-email#token=abc123");
    const api = stubApi((call) =>
      call.method === "POST" && call.path === "/email-verifications" ? ok({ accountStatus: "ACTIVE" }, 201) : undefined,
    );
    renderAt("/verify-email");

    expect(await screen.findByText("이메일 확인이 끝났습니다. 이제 로그인할 수 있습니다.")).toBeInTheDocument();
    expect(window.location.hash).toBe("");
    const verification = api.calls.filter((call) => call.path === "/email-verifications");
    // 한 번만 보낸다(토큰은 일회용이다).
    expect(verification).toHaveLength(1);
    expect(verification[0]?.body).toEqual({ token: "abc123" });
  });

  it("offers to resend when the link has expired", async () => {
    window.history.replaceState(null, "", "/verify-email#token=expired");
    stubApi((call) => {
      if (call.path === "/email-verifications") {
        return apiError(422, "TOKEN_INVALID", "링크가 만료되었거나 이미 사용되었습니다. 새 메일을 요청해 주세요.");
      }
      if (call.path === "/email-verification-requests") {
        return ok({}, 202);
      }
      return undefined;
    });
    renderAt("/verify-email");

    expect(await screen.findByRole("alert")).toHaveTextContent("링크가 만료되었거나 이미 사용되었습니다.");
    fireEvent.change(screen.getByLabelText("이메일"), { target: { value: "new@example.com" } });
    fireEvent.click(screen.getByRole("button", { name: "확인 메일 다시 보내기" }));
    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("메일을 다시 보냈습니다"));
  });

  it("asks for a new password when opened from a reset link and keeps the token out of the address", async () => {
    window.history.replaceState(null, "", "/password-reset#token=reset-token");
    const api = stubApi((call) =>
      call.method === "POST" && call.path === "/password-resets" ? ok({}, 201) : undefined,
    );
    renderAt("/password-reset");

    expect(await screen.findByRole("heading", { name: "새 비밀번호 정하기" })).toBeInTheDocument();
    expect(window.location.hash).toBe("");
    fireEvent.change(screen.getByLabelText("새 비밀번호"), { target: { value: "a brand new passphrase" } });
    fireEvent.change(screen.getByLabelText("새 비밀번호 확인"), { target: { value: "a brand new passphrase" } });
    fireEvent.click(screen.getByRole("button", { name: "변경하고 모든 기기에서 로그아웃" }));

    expect(await screen.findByText(/모든 기기에서 로그아웃되었으니/)).toBeInTheDocument();
    expect(api.calls.find((call) => call.path === "/password-resets")?.body).toEqual({
      token: "reset-token",
      newPassword: "a brand new passphrase",
    });
  });
});
