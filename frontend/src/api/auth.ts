// 인증·내 계정 API (REST_API 2.1). 이메일·비밀번호·토큰은 항상 본문으로 보낸다.
import { randomUuid } from "./uuid";
import { ApiError, apiFetch, apiSend, clearCsrfToken } from "./client";

export interface Me {
  id: string;
  email: string;
  nickname: string;
  accountStatus: string;
  communityRestrictedUntil: string | null;
  permissions: string[];
  /** 계좌 불러오기가 이 환경에서 켜져 있는지. 꺼져 있으면 버튼을 그리지 않는다. */
  accountImportEnabled: boolean;
  version: number;
}

export interface SessionInfo {
  sessionManagementId: string;
  current: boolean;
  authenticatedAt: string;
  lastSeenAt: string;
  maskedIp: string | null;
  userAgentSummary: string | null;
}

/** 로그인하지 않았으면 null. */
export async function fetchMe(): Promise<Me | null> {
  try {
    return await apiFetch<Me>("/me");
  } catch (error) {
    if (error instanceof ApiError && error.status === 401) {
      return null;
    }
    throw error;
  }
}

export async function login(email: string, password: string): Promise<void> {
  try {
    await apiSend("POST", "/sessions", { email, password });
  } finally {
    // 로그인하면 세션과 CSRF 토큰이 바뀐다.
    clearCsrfToken();
  }
}

export async function logout(): Promise<void> {
  try {
    await apiSend("DELETE", "/sessions/current");
  } finally {
    clearCsrfToken();
  }
}

/** 관리자가 준 일회용 링크의 토큰으로 비밀번호를 정한다(새 계정의 첫 비밀번호, 잊어버린 비밀번호 모두). */
export function resetPassword(token: string, newPassword: string): Promise<unknown> {
  return apiSend("POST", "/password-resets", { token, newPassword });
}

export function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  return apiSend("PUT", "/me/password", { currentPassword, newPassword });
}

export function changeNickname(nickname: string, version: number): Promise<Me> {
  return apiSend("PATCH", "/me", { nickname }, {
    "Content-Type": "application/merge-patch+json",
    "If-Match": `"v${version}"`,
  });
}

export async function listSessions(): Promise<SessionInfo[]> {
  const page = await apiFetch<{ items: SessionInfo[] }>("/me/sessions");
  return page.items;
}

export function terminateSession(sessionManagementId: string): Promise<void> {
  return apiSend("DELETE", `/me/sessions/${encodeURIComponent(sessionManagementId)}`);
}

export function terminateOtherSessions(): Promise<void> {
  return apiSend("DELETE", "/me/sessions?scope=others");
}

/** 민감한 동작 전 비밀번호 재확인. 5분 동안 유효하다. */
export interface AiKey {
  id: string;
  name: string;
  hint: string;
  createdAt: string;
  expiresAt: string;
  lastUsedAt: string | null;
}

/** `key`는 만들 때만 온다. */
export interface AiKeyCreated {
  item: AiKey;
  key: string;
}

export async function listAiKeys(): Promise<AiKey[]> {
  return (await apiFetch<{ items: AiKey[] }>("/me/ai-keys")).items;
}

export function createAiKey(name: string): Promise<AiKeyCreated> {
  return apiSend("POST", "/me/ai-keys", { name });
}

export function deleteAiKey(id: string): Promise<void> {
  return apiSend("DELETE", `/me/ai-keys/${id}`);
}

export function reauthenticate(password: string): Promise<void> {
  return apiSend("POST", "/reauthentications", { password });
}

/** 탈퇴 접수. 성공하면 모든 세션이 끝난다. */
export async function requestWithdrawal(): Promise<void> {
  await apiSend("POST", "/me/withdrawal-requests", undefined, { "Idempotency-Key": randomUuid() });
  clearCsrfToken();
}
