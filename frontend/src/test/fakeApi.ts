import { vi } from "vitest";

export interface RecordedCall {
  method: string;
  path: string;
  body: unknown;
  headers: Headers;
}

type Handler = (call: RecordedCall) => Response | undefined;

export function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

export function ok(data: unknown, status = 200): Response {
  return json(status, { data, meta: { requestId: "test" } });
}

export function apiError(status: number, code: string, message: string): Response {
  return json(status, { error: { code, message, details: {} }, meta: { requestId: "test" } });
}

/**
 * `fetch`를 가짜 API로 바꾼다. CSRF 토큰 요청은 기본으로 답하고, 나머지는 `handler`가 답한다.
 * 호출 기록(`calls`)으로 실제로 무엇을 보냈는지 확인한다.
 */
export function stubApi(handler: Handler): { calls: RecordedCall[] } {
  const calls: RecordedCall[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = typeof input === "string" ? input : input.toString();
      const call: RecordedCall = {
        method: (init?.method ?? "GET").toUpperCase(),
        path: url.replace(/^\/api\/v1/, ""),
        body: typeof init?.body === "string" ? (JSON.parse(init.body) as unknown) : undefined,
        headers: new Headers(init?.headers),
      };
      calls.push(call);
      if (call.method === "GET" && call.path === "/csrf-token") {
        return ok({ token: "csrf-1", headerName: "X-CSRF-TOKEN" });
      }
      const response = handler(call);
      if (response === undefined) {
        throw new Error(`Unexpected API call: ${call.method} ${call.path}`);
      }
      return response;
    }),
  );
  return { calls };
}
