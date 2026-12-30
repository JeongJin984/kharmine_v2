import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { type RecordedCall, apiError, ok, stubApi } from "../../test/fakeApi";
import { ME_QUERY_KEY } from "../auth/useMe";
import { AccountImportButton } from "./AccountImport";

const ME = {
  id: "u-1", email: "jay@example.com", nickname: "제이", accountStatus: "ACTIVE",
  communityRestrictedUntil: null, permissions: [], version: 1,
};

const KEY = "user-app-key-1234";
const SECRET = "user-app-secret-1234";
const PREVIEW = {
  broker: "LS_SEC",
  overseasRead: false,
  holdings: [
    { instrumentId: "i-1", market: "XKRX", symbol: "005930", name: "삼성전자", currency: "KRW", quantity: "10.0000000000", averageCost: "70000.0000000000", unsupportedReason: null },
    { instrumentId: null, market: null, symbol: "035720", name: "카카오", currency: "KRW", quantity: "5", averageCost: null, unsupportedReason: "CREDIT" },
  ],
  cash: [{ currency: "KRW", amount: "1500000" }, { currency: "USD", amount: "-3" }],
};

let client: QueryClient;

function mount(handler: (call: RecordedCall) => Response | undefined, enabled: boolean) {
  const api = stubApi(handler);
  client = new QueryClient();
  client.setQueryData(ME_QUERY_KEY, { ...ME, accountImportEnabled: enabled });
  const router = createMemoryRouter([
    { path: "/", element: <AccountImportButton /> },
    { path: "/portfolios/:id", element: <p>포트폴리오 화면</p> },
  ]);
  render(<QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider>);
  return { ...api, router };
}

function open(handler: (call: RecordedCall) => Response | undefined) {
  const mounted = mount(handler, true);
  fireEvent.click(screen.getByRole("button", { name: "실물 계좌 연동하기" }));
  return mounted;
}

function enterKeys() {
  fireEvent.change(screen.getByLabelText(/앱키/), { target: { value: KEY } });
  fireEvent.change(screen.getByLabelText(/시크릿키/), { target: { value: SECRET } });
  fireEvent.click(screen.getByRole("button", { name: "불러오기" }));
}

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () { this.setAttribute("open", ""); };
  HTMLDialogElement.prototype.close = function () { this.removeAttribute("open"); };
});

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

it("loads with the key, saves the edited composition without it, and opens the new portfolio", async () => {
  const { calls, router } = open((call) => {
    if (call.path === "/account-imports/preview") return ok(PREVIEW);
    if (call.path === "/account-imports") return ok({ portfolioId: "p-1" }, 201);
    return undefined;
  });
  expect(screen.getByText(/자동으로 갱신되지는 않습니다/)).toBeInTheDocument();
  enterKeys();
  expect(await screen.findByRole("heading", { name: "예상 포트폴리오 구성" })).toBeInTheDocument();
  expect(screen.getByText("아직 저장하지 않았습니다.")).toBeInTheDocument();
  expect(screen.getByText("제외: 신용·대출 잔고")).toBeInTheDocument();
  expect(screen.getByText("제외: 마이너스 현금")).toBeInTheDocument();
  expect(screen.getByText(/해외 잔고는 읽지 못했습니다/)).toBeInTheDocument();
  // 불러온 뒤에는 키가 화면·캐시·브라우저 저장소에 없다.
  expect(document.body.innerHTML).not.toContain(KEY);
  await waitFor(() => expect(JSON.stringify(client.getMutationCache().getAll().map((m) => m.state))).not.toContain(KEY));
  expect(JSON.stringify({ ...localStorage, ...sessionStorage })).not.toContain(KEY);

  const quantity = screen.getByLabelText("삼성전자 (005930) 수량");
  expect(quantity).toHaveValue("10");
  const button = screen.getByRole("button", { name: "저장" });
  for (const wrong of ["0", "", "-1", "열"]) {
    fireEvent.change(quantity, { target: { value: wrong } });
    expect(button).toBeDisabled();
  }
  fireEvent.change(quantity, { target: { value: "1,012" } });
  fireEvent.change(screen.getByLabelText("삼성전자 (005930) 평균 단가"), { target: { value: "" } });
  expect(screen.getByLabelText("카카오 (035720) 포함")).toBeDisabled();
  fireEvent.click(screen.getByLabelText("현금 (KRW) 포함"));
  fireEvent.change(screen.getByLabelText(/계좌·포트폴리오 이름/), { target: { value: "내 계좌" } });
  fireEvent.click(screen.getByRole("button", { name: "저장" }));
  await waitFor(() => expect(router.state.location.pathname).toBe("/portfolios/p-1"));
  const save = calls.find((call) => call.path === "/account-imports");
  expect(save?.body).toEqual({
    broker: "LS_SEC",
    name: "내 계좌",
    holdings: [{ instrumentId: "i-1", quantity: "1012" }],
    cash: [],
  });
  expect(save?.headers.get("Idempotency-Key")).toBeTruthy();
});

it("closes without saving and forgets the key", async () => {
  const { calls } = open((call) => (call.path === "/account-imports/preview" ? ok(PREVIEW) : undefined));
  enterKeys();
  fireEvent.click(await screen.findByRole("button", { name: "저장하지 않고 닫기" }));
  expect(screen.queryByText("아직 저장하지 않았습니다.")).not.toBeInTheDocument();
  expect(calls.some((call) => call.path === "/account-imports")).toBe(false);
  fireEvent.click(screen.getByRole("button", { name: "실물 계좌 연동하기" }));
  expect(screen.getByLabelText(/앱키/)).toHaveValue("");
});

it("shows why the broker refused the key", async () => {
  open((call) =>
    call.path === "/account-imports/preview"
      ? apiError(422, "BROKER_CREDENTIALS_REJECTED", "LS증권이 키를 받아들이지 않았습니다.") : undefined);
  enterKeys();
  expect(await screen.findByRole("alert")).toHaveTextContent("LS증권이 키를 받아들이지 않았습니다.");
  expect(screen.getByLabelText(/앱키/)).toBeInTheDocument();
});

it("retries the same composition with the same key, and an edited one with a new key", async () => {
  const { calls } = open((call) =>
    call.path === "/account-imports/preview" ? ok(PREVIEW) : apiError(503, "BROKER_UNAVAILABLE", "잠시 후 다시"));
  enterKeys();
  const saves = () => calls.filter((call) => call.path === "/account-imports");
  const press = async (count: number) => {
    await waitFor(() => expect(screen.getByRole("button", { name: "저장" })).toBeEnabled());
    fireEvent.click(screen.getByRole("button", { name: "저장" }));
    await waitFor(() => expect(saves()).toHaveLength(count));
  };
  await press(1);
  await press(2);
  await waitFor(() => expect(screen.getByRole("button", { name: "저장" })).toBeEnabled());
  fireEvent.change(screen.getByLabelText("삼성전자 (005930) 수량"), { target: { value: "11" } });
  await press(3);
  const keys = saves().map((call) => call.headers.get("Idempotency-Key"));
  expect(keys[1]).toBe(keys[0]);
  expect(keys[2]).not.toBe(keys[0]);
});

it("replaces the key form with a loading message until the broker answers", async () => {
  open(() => undefined);
  vi.stubGlobal("fetch", vi.fn(() => new Promise<Response>(() => undefined)));
  enterKeys();
  expect(await screen.findByText("불러오는 중…")).toBeInTheDocument();
  expect(screen.queryByLabelText(/앱키/)).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "취소" }));
  expect(screen.queryByText("불러오는 중…")).not.toBeInTheDocument();
});

it("does not offer the import where it is switched off, so no broker key is ever typed", () => {
  const { calls } = mount(() => undefined, false);
  expect(screen.queryByRole("button", { name: "실물 계좌 연동하기" })).not.toBeInTheDocument();
  expect(calls.some((call) => call.path.startsWith("/account-imports"))).toBe(false);
});
