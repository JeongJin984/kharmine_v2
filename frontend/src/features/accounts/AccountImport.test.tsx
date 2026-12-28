import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { type RecordedCall, apiError, ok, stubApi } from "../../test/fakeApi";
import { AccountImportButton } from "./AccountImport";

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

function open(handler: (call: RecordedCall) => Response | undefined) {
  const api = stubApi(handler);
  client = new QueryClient();
  const router = createMemoryRouter([
    { path: "/", element: <AccountImportButton /> },
    { path: "/portfolios/:id", element: <p>포트폴리오 화면</p> },
  ]);
  render(<QueryClientProvider client={client}><RouterProvider router={router} /></QueryClientProvider>);
  fireEvent.click(screen.getByRole("button", { name: "계좌 불러오기" }));
  return { ...api, router };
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

it("loads with the key, saves without it, and opens the new portfolio", async () => {
  const { calls, router } = open((call) => {
    if (call.path === "/account-imports/preview") return ok(PREVIEW);
    if (call.path === "/account-imports") return ok({ portfolioId: "p-1" }, 201);
    return undefined;
  });
  enterKeys();
  expect(await screen.findByText("아직 저장하지 않았습니다.")).toBeInTheDocument();
  expect(screen.getByText("제외: 신용·대출 잔고")).toBeInTheDocument();
  expect(screen.getByText("제외: 마이너스 현금")).toBeInTheDocument();
  expect(screen.getByText(/해외 잔고는 읽지 못했습니다/)).toBeInTheDocument();
  // 불러온 뒤에는 키가 화면·캐시·브라우저 저장소에 없다.
  expect(document.body.innerHTML).not.toContain(KEY);
  await waitFor(() => expect(JSON.stringify(client.getMutationCache().getAll().map((m) => m.state))).not.toContain(KEY));
  expect(JSON.stringify({ ...localStorage, ...sessionStorage })).not.toContain(KEY);

  fireEvent.change(screen.getByLabelText(/계좌·포트폴리오 이름/), { target: { value: "내 계좌" } });
  fireEvent.click(screen.getByRole("button", { name: "저장하고 포트폴리오 만들기" }));
  await waitFor(() => expect(router.state.location.pathname).toBe("/portfolios/p-1"));
  const save = calls.find((call) => call.path === "/account-imports");
  expect(save?.body).toEqual({
    broker: "LS_SEC",
    name: "내 계좌",
    holdings: [{ instrumentId: "i-1", quantity: "10.0000000000", averageCost: "70000.0000000000" }],
    cash: [{ currency: "KRW", amount: "1500000" }],
  });
  expect(save?.headers.get("Idempotency-Key")).toBeTruthy();
});

it("closes without saving and forgets the key", async () => {
  const { calls } = open((call) => (call.path === "/account-imports/preview" ? ok(PREVIEW) : undefined));
  enterKeys();
  fireEvent.click(await screen.findByRole("button", { name: "저장하지 않고 닫기" }));
  expect(screen.queryByText("아직 저장하지 않았습니다.")).not.toBeInTheDocument();
  expect(calls.some((call) => call.path === "/account-imports")).toBe(false);
  fireEvent.click(screen.getByRole("button", { name: "계좌 불러오기" }));
  expect(screen.getByLabelText(/앱키/)).toHaveValue("");
});

it("shows why the broker refused the key", async () => {
  open((call) =>
    call.path === "/account-imports/preview"
      ? apiError(422, "BROKER_CREDENTIALS_REJECTED", "LS증권이 키를 받아들이지 않았습니다.") : undefined);
  enterKeys();
  expect(await screen.findByRole("alert")).toHaveTextContent("LS증권이 키를 받아들이지 않았습니다.");
});
