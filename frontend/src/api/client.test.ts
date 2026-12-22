import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, apiFetch } from "./client";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("apiFetch", () => {
  it("returns data from the success envelope and sends the session cookie only to the same origin", async () => {
    const fetchMock = vi.fn(async () => jsonResponse(200, { data: { total: "10000000.0000000000" }, meta: { requestId: "r1" } }));
    vi.stubGlobal("fetch", fetchMock);

    const data = await apiFetch<{ total: string }>("/assets");

    // Decimal은 문자열 그대로 받는다.
    expect(data.total).toBe("10000000.0000000000");
    expect(fetchMock).toHaveBeenCalledWith("/api/v1/assets", expect.objectContaining({ credentials: "same-origin" }));
  });

  it("throws ApiError carrying the server error code and request id", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () =>
        jsonResponse(401, {
          error: { code: "AUTHENTICATION_REQUIRED", message: "로그인이 필요합니다.", details: {} },
          meta: { requestId: "r2" },
        }),
      ),
    );

    const error = await apiFetch("/assets").catch((e: unknown) => e);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 401, code: "AUTHENTICATION_REQUIRED", requestId: "r2" });
  });

  it("does not invent a server code when the error body is not an envelope", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => new Response("<html>Bad Gateway</html>", { status: 502 })));

    const error = await apiFetch("/assets").catch((e: unknown) => e);

    expect(error).toMatchObject({ status: 502, code: "UNKNOWN" });
  });

  it("returns undefined for 204", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => new Response(null, { status: 204 })));

    await expect(apiFetch<void>("/accounts/1", { method: "DELETE" })).resolves.toBeUndefined();
  });
});
