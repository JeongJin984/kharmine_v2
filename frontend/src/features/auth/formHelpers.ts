import { ApiError } from "../../api/client";

export const PASSWORD_MIN = 12;
export const PASSWORD_MAX = 128;
export const NICKNAME_MIN = 2;
export const NICKNAME_MAX = 20;

/** 화면에 보여 줄 오류 문구. 서버가 준 문구를 그대로 쓴다. */
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return error.message;
  }
  return "서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.";
}

export function errorCode(error: unknown): string | null {
  return error instanceof ApiError ? error.code : null;
}

/** 비밀번호 설정 링크의 `#token=…`에서 토큰을 꺼낸다. 없으면 null. */
export function tokenFromHash(hash: string): string | null {
  const params = new URLSearchParams(hash.startsWith("#") ? hash.slice(1) : hash);
  const token = params.get("token");
  return token && token.length > 0 ? token : null;
}

/** 토큰을 읽은 즉시 주소에서 지운다(뒤로 가기·화면 공유로 새지 않게, REST_API 1.10). */
export function removeTokenFromAddress(): void {
  window.history.replaceState(null, "", window.location.pathname);
}
