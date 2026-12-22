import { afterEach, describe, expect, it, vi } from "vitest";
import { apiError, ok, stubApi } from "../test/fakeApi";
import { ApiError, apiFetch, apiSend, clearCsrfToken } from "./client";

afterEach(() => {
  vi.unstubAllGlobals();
  clearCsrfToken();
});

describe("apiFetch", () => {
  it("returns data from the success envelope and sends the session cookie only to the same origin", async () => {
    stubApi(() => ok({ total: "10000000.0000000000" }));

    const data = await apiFetch<{ total: string }>("/assets");

    // Decimal은 문자열 그대로 받는다.
    expect(data.total).toBe("10000000.0000000000");
    expect(fetch).toHaveBeenCalledWith("/api/v1/assets", expect.objectContaining({ credentials: "same-origin" }));
  });

  it("throws ApiError carrying the server error code and request id", async () => {
    stubApi(() => apiError(401, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다."));

    const error = await apiFetch("/assets").catch((e: unknown) => e);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 401, code: "AUTHENTICATION_REQUIRED", requestId: "test" });
  });

  it("does not invent a server code when the error body is not an envelope", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => new Response("<html>Bad Gateway</html>", { status: 502 })));

    const error = await apiFetch("/assets").catch((e: unknown) => e);

    expect(error).toMatchObject({ status: 502, code: "UNKNOWN" });
  });

  it("returns undefined for 204", async () => {
    stubApi(() => new Response(null, { status: 204 }));

    await expect(apiSend<void>("DELETE", "/sessions/current")).resolves.toBeUndefined();
  });
});

describe("CSRF token handling", () => {
  it("does not request a token for reads", async () => {
    const api = stubApi(() => ok({}));

    await apiFetch("/me");

    expect(api.calls.map((call) => call.path)).toEqual(["/me"]);
  });

  it("fetches the token once and sends it with every state-changing request", async () => {
    const api = stubApi(() => ok({}, 201));

    await apiSend("POST", "/users", { email: "a@example.com" });
    await apiSend("PUT", "/me/password", { currentPassword: "x" });

    expect(api.calls.map((call) => `${call.method} ${call.path}`)).toEqual([
      "GET /csrf-token",
      "POST /users",
      "PUT /me/password",
    ]);
    expect(api.calls[1]?.headers.get("X-CSRF-TOKEN")).toBe("csrf-1");
    expect(api.calls[2]?.headers.get("X-CSRF-TOKEN")).toBe("csrf-1");
    expect(api.calls[1]?.headers.get("Content-Type")).toBe("application/json");
    expect(api.calls[1]?.body).toEqual({ email: "a@example.com" });
  });

  it("gets a fresh token and retries once when the server says the token is stale", async () => {
    let attempts = 0;
    const api = stubApi((call) => {
      if (call.path !== "/me/password") {
        return undefined;
      }
      attempts += 1;
      return attempts === 1 ? apiError(403, "CSRF_INVALID", "요청을 확인하지 못했습니다.") : new Response(null, { status: 204 });
    });

    await apiSend("PUT", "/me/password", { currentPassword: "x" });

    expect(api.calls.map((call) => `${call.method} ${call.path}`)).toEqual([
      "GET /csrf-token",
      "PUT /me/password",
      "GET /csrf-token",
      "PUT /me/password",
    ]);
  });

  it("gives up after one retry", async () => {
    stubApi(() => apiError(403, "CSRF_INVALID", "요청을 확인하지 못했습니다."));

    const error = await apiSend("POST", "/sessions", {}).catch((e: unknown) => e);

    expect(error).toMatchObject({ status: 403, code: "CSRF_INVALID" });
    expect(vi.mocked(fetch).mock.calls.filter(([url]) => url === "/api/v1/sessions")).toHaveLength(2);
  });
});
