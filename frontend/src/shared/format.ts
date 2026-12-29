// 표시용 서식. 서버가 준 Decimal 문자열을 숫자로 바꾸지 않고 글자 그대로 다룬다(부동소수점 오차 방지).
import type { CalculationStatus, EntryType, Freshness } from "../api/ledger";

/**
 * Decimal 문자열에 천 단위 쉼표를 넣고, 소수 끝의 0을 지운다. 보여 줄 자리보다 길면 반올림한다(5부터 올림, 음수는 크기 기준). 값이 없으면 "–"(0으로 바꾸지 않는다).
 * 예: "10000000.0000000000" → "10,000,000", "0.5000000000" → "0.5".
 */
export function formatDecimal(value: string | null | undefined, maxFractionDigits = 10): string {
  if (value === null || value === undefined || value === "") {
    return "–";
  }
  const negative = value.startsWith("-");
  const unsigned = negative ? value.slice(1) : value;
  const [integerPart = "0", fractionPart = ""] = unsigned.split(".");
  const kept = BigInt(integerPart + fractionPart.slice(0, maxFractionDigits).padEnd(maxFractionDigits, "0"));
  const rounded = fractionPart.charAt(maxFractionDigits) >= "5" ? kept + 1n : kept;
  const digits = rounded.toString().padStart(maxFractionDigits + 1, "0");
  const grouped = digits.slice(0, digits.length - maxFractionDigits).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  const fraction = digits.slice(digits.length - maxFractionDigits).replace(/0+$/, "");
  const text = fraction ? `${grouped}.${fraction}` : grouped;
  return negative && text !== "0" ? `-${text}` : text;
}

export function formatKrw(value: string | null | undefined): string {
  return value === null || value === undefined ? "–" : `${formatDecimal(value, 0)}원`;
}

export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) {
    return "–";
  }
  return new Date(iso).toLocaleString("ko-KR", { dateStyle: "medium", timeStyle: "short" });
}

/** 상태는 색만으로 구분하지 않고 글자로 쓴다 (SPEC 15장). */
export const FRESHNESS_LABEL: Record<Freshness, string> = {
  FRESH: "최신",
  STALE: "갱신 지연",
  MISSING: "가격 없음",
};

export const CALCULATION_LABEL: Record<CalculationStatus, string> = {
  COMPLETE: "계산됨",
  INCOMPLETE: "계산 불가(가격·환율 없음)",
  ZERO_VALUE: "평가액 0",
  UNSUPPORTED: "평가 제외(마이너스 현금)",
};

export const ENTRY_TYPE_LABEL: Record<EntryType, string> = {
  OPENING_POSITION: "기초 보유",
  BUY: "매수",
  SELL: "매도",
  CASH_IN: "입금",
  CASH_OUT: "출금",
  DIVIDEND: "배당",
  FEE: "수수료",
  TAX: "세금",
  ADJUSTMENT: "보유 맞추기",
};

/** 비중(%). 소수 둘째 자리까지 보여 준다. 값이 없으면 "–". */
export function formatPct(value: string | null | undefined): string {
  return formatDecimal(value, 2);
}

/** 이탈폭(%p). 양수에는 +를 붙인다. `+5%p`이지 `+5%`가 아니다. */
export function formatDrift(value: string | null | undefined): string {
  if (value === null || value === undefined || value === "") {
    return "–";
  }
  const text = formatDecimal(value, 2);
  return text.startsWith("-") || text === "0" ? `${text}%p` : `+${text}%p`;
}

/** 수익률(%). 비율이라 %p가 아니다. */
export function formatReturn(value: string | null | undefined): string {
  return formatDrift(value).replace("%p", "%");
}

export function formatDate(iso: string | null | undefined): string {
  if (!iso) {
    return "–";
  }
  return new Date(iso).toLocaleDateString("ko-KR", { dateStyle: "medium" });
}

export const DRIFT_LABEL = {
  IN_BAND: "범위 안",
  OUT_OF_BAND: "허용 초과",
  UNVERIFIED: "확인 필요(시세 지연)",
  NOT_CALCULABLE: "계산 불가",
} as const;

export const PORTFOLIO_STATUS_LABEL = {
  DRAFT: "계획 전",
  ACTIVE: "진행 중",
  ARCHIVED: "보관됨",
} as const;
