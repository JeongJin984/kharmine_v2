// 계좌 불러오기 API (REST_API 2.2, ADR 0020).
// 키는 preview 요청 본문으로만 보낸다. 저장소·쿼리 캐시·주소에 두지 않는다. 저장 요청에는 키가 없다.
import { apiSend } from "./client";

export type Broker = "LS_SEC";
export type UnsupportedReason = "CREDIT" | "NOT_A_STOCK" | "UNKNOWN_INSTRUMENT" | "FRACTIONAL_QUANTITY";

export interface ImportedHolding {
  instrumentId: string | null;
  market: string | null;
  symbol: string;
  name: string;
  currency: string;
  quantity: string;
  averageCost: string | null;
  unsupportedReason: UnsupportedReason | null;
}

export interface ImportPreview {
  broker: Broker;
  holdings: ImportedHolding[];
  cash: { currency: string; amount: string }[];
  overseasRead: boolean;
}

export function previewImport(broker: Broker, appKey: string, appSecret: string): Promise<ImportPreview> {
  return apiSend("POST", "/account-imports/preview", { broker, appKey, appSecret });
}

/** 사용자가 확인하고 고친 구성. 값은 쉼표 없는 Decimal 문자열이다. 키는 들어가지 않는다. */
export interface ImportDraft {
  broker: Broker;
  name: string;
  holdings: { instrumentId: string; quantity: string; averageCost?: string }[];
  cash: { currency: string; amount: string }[];
}

/** @param key 구성 하나에 하나. 응답을 못 받아 다시 눌러도 두 번 저장되지 않는다. */
export function saveImport(draft: ImportDraft, key: string): Promise<{ portfolioId: string }> {
  return apiSend("POST", "/account-imports", draft, { "Idempotency-Key": key });
}
