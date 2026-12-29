import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { afterEach, expect, it, vi } from "vitest";
import { clearCsrfToken } from "../../api/client";
import { ok, stubApi } from "../../test/fakeApi";
import { AiSettingsPage } from "./AiSettingsPage";

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

it("asks for the password, shows the key once, and removes a key", async () => {
  const item = { id: "k-1", name: "노트북", hint: "wxyz", createdAt: "2026-12-29T00:00:00Z", expiresAt: "2099-03-29T00:00:00Z", lastUsedAt: null };
  let items: (typeof item)[] = [];
  const { calls } = stubApi((call) => {
    if (call.path === "/reauthentications") {
      return ok({}, 201);
    }
    if (call.path === "/me/ai-keys" && call.method === "POST") {
      items = [item];
      return ok({ item, key: "khm_secret-wxyz" }, 201);
    }
    if (call.path === "/me/ai-keys/k-1" && call.method === "DELETE") {
      items = [];
      return new Response(null, { status: 204 });
    }
    return call.path === "/me/ai-keys" ? ok({ items, nextCursor: null }) : undefined;
  });
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <AiSettingsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await screen.findByText("아직 만든 키가 없습니다.");
  expect(screen.getByText(/AI가 볼 수도 바꿀 수도 없습니다/)).toBeTruthy();
  const submit = screen.getByRole("button", { name: "키 만들기" });
  expect(submit).toHaveProperty("disabled", true);
  fireEvent.change(screen.getByLabelText(/^이름/), { target: { value: "노트북" } });
  fireEvent.change(screen.getByLabelText("비밀번호 재확인"), { target: { value: "pw" } });
  fireEvent.click(submit);

  expect(await screen.findByDisplayValue("khm_secret-wxyz")).toBeTruthy();
  expect(screen.getByDisplayValue(/claude mcp add .*Bearer khm_secret-wxyz/)).toBeTruthy();
  const writes = calls.filter((call) => call.method === "POST").map((call) => call.path);
  expect(writes).toEqual(["/reauthentications", "/me/ai-keys"]);

  fireEvent.click(screen.getByRole("button", { name: /닫기/ }));
  expect(screen.queryByDisplayValue(/khm_secret/)).toBeNull();
  fireEvent.click(await screen.findByRole("button", { name: "노트북 키 지우기" }));
  await waitFor(() => expect(screen.getByText("아직 만든 키가 없습니다.")).toBeTruthy());
});
