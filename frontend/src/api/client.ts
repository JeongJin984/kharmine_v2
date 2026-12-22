// 사용자 REST API 클라이언트 (REST_API 1장).
// 인증은 세션 쿠키로만 한다. 토큰을 localStorage나 Authorization 헤더로 다루지 않는다.
// 금액·수량·비율은 서버가 준 Decimal 문자열을 그대로 쓰고, 프런트에서 계산하지 않는다.

const BASE_URL = "/api/v1";
const SAFE_METHODS = new Set(["GET", "HEAD", "OPTIONS"]);

export interface ApiMeta {
  requestId: string | null;
}

interface SuccessEnvelope<T> {
  data: T;
  meta: ApiMeta;
}

interface ErrorEnvelope {
  error: {
    code: string;
    message: string;
    details?: Record<string, string>;
  };
  meta?: ApiMeta;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly details: Record<string, string>;
  readonly requestId: string | null;

  constructor(status: number, code: string, message: string, details: Record<string, string>, requestId: string | null) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
    this.details = details;
    this.requestId = requestId;
  }
}

interface CsrfToken {
  token: string;
  headerName: string;
}

// CSRF 토큰은 메모리에만 둔다. 로그인·로그아웃 뒤에는 서버 토큰이 바뀌므로 비운다.
let csrfToken: CsrfToken | null = null;

export function clearCsrfToken(): void {
  csrfToken = null;
}

function isErrorEnvelope(value: unknown): value is ErrorEnvelope {
  if (typeof value !== "object" || value === null || !("error" in value)) {
    return false;
  }
  const error = (value as { error: unknown }).error;
  return (
    typeof error === "object" &&
    error !== null &&
    typeof (error as { code?: unknown }).code === "string" &&
    typeof (error as { message?: unknown }).message === "string"
  );
}

async function readJson(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch {
    return undefined;
  }
}

async function request<T>(path: string, init: RequestInit, headers: Headers): Promise<T> {
  const response = await fetch(`${BASE_URL}${path}`, {
    ...init,
    headers,
    credentials: "same-origin",
  });

  if (response.status === 204) {
    return undefined as T;
  }

  const body = await readJson(response);

  if (!response.ok) {
    if (isErrorEnvelope(body)) {
      throw new ApiError(
        response.status,
        body.error.code,
        body.error.message,
        body.error.details ?? {},
        body.meta?.requestId ?? null,
      );
    }
    // 봉투가 아닌 오류(프록시 오류 등). 서버가 준 코드가 없으므로 코드를 지어내지 않는다.
    throw new ApiError(response.status, "UNKNOWN", "요청을 처리하지 못했습니다.", {}, null);
  }

  if (typeof body !== "object" || body === null || !("data" in body)) {
    throw new ApiError(response.status, "UNKNOWN", "응답 형식이 올바르지 않습니다.", {}, null);
  }
  return (body as SuccessEnvelope<T>).data;
}

async function currentCsrfToken(): Promise<CsrfToken> {
  if (csrfToken === null) {
    csrfToken = await request<CsrfToken>("/csrf-token", {}, new Headers({ Accept: "application/json" }));
  }
  return csrfToken;
}

/**
 * `/api/v1` 아래 경로를 호출하고 봉투의 `data`를 돌려준다.
 * 204는 `undefined`. 오류 응답은 `ApiError`로 던진다.
 * 변경 요청(POST·PUT·PATCH·DELETE)에는 CSRF 토큰을 자동으로 붙이고, 토큰이 낡았으면 한 번만 다시 받아 재시도한다.
 */
export async function apiFetch<T>(path: string, init: RequestInit = {}): Promise<T> {
  const method = (init.method ?? "GET").toUpperCase();
  const buildHeaders = async (): Promise<Headers> => {
    const headers = new Headers(init.headers);
    headers.set("Accept", "application/json");
    if (!SAFE_METHODS.has(method)) {
      const csrf = await currentCsrfToken();
      headers.set(csrf.headerName, csrf.token);
    }
    return headers;
  };

  try {
    return await request<T>(path, init, await buildHeaders());
  } catch (error) {
    if (error instanceof ApiError && error.code === "CSRF_INVALID" && !SAFE_METHODS.has(method)) {
      clearCsrfToken();
      return request<T>(path, init, await buildHeaders());
    }
    throw error;
  }
}

/** JSON 본문을 보내는 변경 요청. */
export function apiSend<T>(
  method: "POST" | "PUT" | "PATCH" | "DELETE",
  path: string,
  body?: unknown,
  headers: Record<string, string> = {},
): Promise<T> {
  const init: RequestInit = { method, headers: { ...headers } };
  if (body !== undefined) {
    init.body = JSON.stringify(body);
    (init.headers as Record<string, string>)["Content-Type"] ??= "application/json";
  }
  return apiFetch<T>(path, init);
}
