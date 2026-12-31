// 포트폴리오·배정·계획·점검·평가 이력 API (REST_API 2.3).
// 금액·비중·이탈은 서버가 계산한 Decimal 문자열 그대로다. 프런트에서 계산하지 않는다.
import { randomUuid } from "./uuid";
import { apiFetch, apiSend } from "./client";
import type { CalculationStatus, Freshness, PortfolioKind, PriceSource } from "./ledger";

export type PortfolioStatus = "DRAFT" | "ACTIVE" | "ARCHIVED";
export type DriftState = "IN_BAND" | "OUT_OF_BAND" | "UNVERIFIED" | "NOT_CALCULABLE";
export type ItemKind = "SECURITY" | "CASH";

export interface PlanSummary {
  versionNumber: number;
  effectiveFrom: string;
  title: string;
  summary: string | null;
  readingMinutes: number;
  changeReason: string;
  defaultTolerancePp: string;
}

export interface Valuation {
  valuationAt: string;
  totalValueKrw: string | null;
  knownValueKrw: string | null;
  calculationStatus: CalculationStatus;
  freshness: Freshness;
  priceSource: PriceSource | null;
  priceAsOfMin: string | null;
  priceAsOfMax: string | null;
  unknownAssetSlotIds: string[];
  excludedAssetSlotIds: string[];
  outOfBandCount: number;
  snapshotId: string | null;
  /** 입력이 바뀌었는데 아직 새 평가가 저장되지 않았으면 true. */
  recalculationPending: boolean;
  /** 담은 단가 대비 손익(현재 환율로 환산). 계산할 수 없으면 null. */
  profitKrw: string | null;
  returnPct: string | null;
  /** 담은 단가를 모르거나 지원하지 않아 수익률에서 뺀 종목 수. */
  returnExcludedCount: number;
}

export interface Portfolio {
  portfolioId: string;
  name: string;
  description: string | null;
  baseCurrency: string;
  status: PortfolioStatus;
  /** 아직 담긴 자산이 없으면 null. */
  kind: PortfolioKind | null;
  createdAt: string;
  version: number;
  currentPlan: PlanSummary | null;
  valuation: Valuation;
}

/** 목표·평가 항목 하나. 같은 종목은 계좌 구분 없이 합친 값이다. */
export interface PortfolioItem {
  key: string;
  kind: ItemKind;
  instrumentId: string | null;
  symbol: string | null;
  name: string | null;
  market: string | null;
  currency: string | null;
  /** 이 포트폴리오에 담은 수량의 합(계좌 구분 없이). 과거 스냅샷에는 없다. */
  quantity: string | null;
  valueKrw: string | null;
  targetWeightPct: string | null;
  currentWeightPct: string | null;
  driftPp: string | null;
  tolerancePp: string | null;
  driftState: DriftState;
  /** 이 포트폴리오에 담은 단가(상장 통화). 현금이거나 모르면 null. */
  averageCost: string | null;
  /** 지금 가격(상장 통화). 현금이거나 시세가 없으면 null. */
  price: string | null;
  returnPct: string | null;
}

export interface PortfolioHolding {
  allocationId: string;
  assetSlotId: string;
  accountId: string;
  key: string;
  quantity: string;
  price: string | null;
  priceAsOf: string | null;
  fxRate: string | null;
  valueKrw: string | null;
  calculationStatus: CalculationStatus;
  freshness: Freshness;
  excluded: boolean;
}

export interface PortfolioDetail {
  portfolio: Portfolio;
  items: PortfolioItem[];
  holdings: PortfolioHolding[];
  /** 계좌 필터로 일부 구성 자산만 보여 주는 중. 비중은 전체 기준이다. */
  partialView: boolean;
  draftVersion: number;
  /** 지금까지의 확정 손익(원화). */
  realizedProfitKrw: string | null;
}

export interface Allocation {
  allocationId: string;
  portfolioId: string;
  assetSlotId: string;
  accountId: string;
  accountName: string | null;
  key: string;
  kind: ItemKind;
  instrumentId: string | null;
  symbol: string | null;
  name: string | null;
  currency: string | null;
  /** null이면 전량 배정. */
  quantity: string | null;
  validFrom: string;
  validTo: string | null;
  version: number;
}

export interface PlanTarget {
  key: string;
  kind: ItemKind;
  instrumentId: string | null;
  symbol: string | null;
  name: string | null;
  currency: string | null;
  label: string;
  targetWeightPct: string;
  tolerancePp: string | null;
}

export interface PlanDraft {
  version: number;
  basePlanVersionNumber: number | null;
  targets: PlanTarget[];
  targetWeightSum: string;
  defaultTolerancePp: string;
  reportTitle: string | null;
  reportSummary: string | null;
  thesisMarkdown: string | null;
  changeReason: string | null;
  /** 마지막으로 AI 연결로 저장했으면 true (ADR 0031). */
  aiWritten: boolean;
  updatedAt: string;
}

export interface PlanDraftInput {
  basePlanVersionNumber?: number | null;
  targets: { key: string; targetWeightPct: string; tolerancePp?: string | null }[];
  defaultTolerancePp: string;
  reportTitle: string | null;
  reportSummary: string | null;
  thesisMarkdown: string;
  changeReason: string | null;
}

export interface PlanDetail {
  versionNumber: number;
  effectiveFrom: string;
  changeReason: string;
  defaultTolerancePp: string;
  reportTitle: string;
  reportSummary: string | null;
  thesisMarkdown: string;
  targets: PlanTarget[];
}

export interface OutlineEntry {
  level: number;
  text: string;
  anchor: string;
}

/** 투자 논리 리포트 뷰어용 읽기 모델. 시세·평가는 없다. */
export interface ThesisReport {
  portfolioId: string;
  portfolioName: string;
  versionNumber: number;
  effectiveFrom: string;
  changeReason: string;
  title: string;
  summary: string | null;
  thesisMarkdown: string;
  outline: OutlineEntry[];
  targets: PlanTarget[];
  readingMinutes: number;
  previousVersionNumber: number | null;
  nextVersionNumber: number | null;
}

export type ReviewDecision = "KEEP" | "REVISE" | "ABANDON";

export interface Review {
  reviewId: string;
  portfolioId: string;
  planVersionNumber: number;
  reviewedAt: string;
  decision: ReviewDecision;
  supportingEvidenceMarkdown: string | null;
  opposingEvidenceMarkdown: string | null;
  nextCheckAt: string | null;
  correctionOfReviewId: string | null;
}

export interface Snapshot {
  snapshotId: string;
  valuationAt: string;
  createdAt: string;
  planVersionNumber: number | null;
  totalValueKrw: string | null;
  knownValueKrw: string | null;
  calculationStatus: CalculationStatus;
  freshness: Freshness;
  priceSource: PriceSource | null;
  unknownAssetSlotIds: string[];
  excludedAssetSlotIds: string[];
  /** 금액을 비운 스냅샷이면 사유가 있다(계좌 삭제·탈퇴). */
  redactionReason: "ACCOUNT_DELETED" | "USER_WITHDRAWN" | null;
  redactedAt: string | null;
}

interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

function idempotencyKey(): string {
  return randomUuid();
}

const MERGE_PATCH = "application/merge-patch+json";

export async function listPortfolios(): Promise<Portfolio[]> {
  return (await apiFetch<Page<Portfolio>>("/portfolios")).items;
}

export function createPortfolio(input: { name: string; description?: string }): Promise<Portfolio> {
  return apiSend("POST", "/portfolios", input, { "Idempotency-Key": idempotencyKey() });
}

export function fetchPortfolio(portfolioId: string, accountId?: string): Promise<PortfolioDetail> {
  return apiFetch(`/portfolios/${portfolioId}${accountId ? `?accountId=${encodeURIComponent(accountId)}` : ""}`);
}

export function updatePortfolio(
  portfolio: Pick<Portfolio, "portfolioId" | "version">,
  changes: { name?: string; description?: string },
): Promise<Portfolio> {
  return apiSend("PATCH", `/portfolios/${portfolio.portfolioId}`, changes, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${portfolio.version}"`,
  });
}

/** 보관. 배정이 모두 끝나고 되돌릴 수 없다. */
export function archivePortfolio(portfolio: Pick<Portfolio, "portfolioId" | "version">): Promise<Portfolio> {
  return apiSend("PATCH", `/portfolios/${portfolio.portfolioId}`, { status: "ARCHIVED" }, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${portfolio.version}"`,
    "Idempotency-Key": idempotencyKey(),
  });
}

/** 딸린 기록까지 지운다. 서버가 지금 이름과 같은지 검사한다. 계좌와 거래는 그대로다. */
export function deletePortfolio(portfolio: Pick<Portfolio, "portfolioId" | "version">, confirmName: string): Promise<void> {
  return apiSend("DELETE", `/portfolios/${portfolio.portfolioId}`, { confirmName }, {
    "If-Match": `"v${portfolio.version}"`,
  });
}

export async function listAllocations(portfolioId: string, activeOnly: boolean): Promise<Allocation[]> {
  return (await apiFetch<Page<Allocation>>(`/portfolios/${portfolioId}/allocations?active=${activeOnly}`)).items;
}

/** quantity가 없으면 전량. */
export async function allocateSlots(portfolioId: string, shares: { assetSlotId: string; quantity?: string }[]): Promise<Allocation[]> {
  const page = await apiSend<Page<Allocation>>("POST", `/portfolios/${portfolioId}/allocations`, { shares }, {
    "Idempotency-Key": idempotencyKey(),
  });
  return page.items;
}

/** 한 계좌의 몫을 바꾸면 어떻게 되는지. 수량은 모두 서버가 계산한다. */
export interface SharePreview {
  allocationId: string | null;
  whole: boolean;
  currentQuantity: string;
  heldQuantity: string;
  unallocatedQuantity: string;
  increase: string;
  /** 매도·출금할 수량. */
  decrease: string;
  /** 보유로 채울 수 없어 더 사거나 입금해야 하는 수량. */
  shortfall: string;
}

export function previewShare(portfolioId: string, assetSlotId: string, quantity: string): Promise<SharePreview> {
  return apiSend("POST", `/portfolios/${portfolioId}/allocations/previews`, { assetSlotId, quantity });
}

/** 셋 중 하나: 다른 포트폴리오로 이동, 수량 변경, 전량으로 변경. */
export function changeAllocation(
  allocation: { allocationId: string; version: number },
  change: { portfolioId: string } | { quantity: string } | { whole: true },
): Promise<Allocation> {
  return apiSend("PATCH", `/allocations/${allocation.allocationId}`, change, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${allocation.version}"`,
    "Idempotency-Key": idempotencyKey(),
  });
}

export function endAllocation(allocation: Pick<Allocation, "allocationId" | "version">): Promise<void> {
  return apiSend("DELETE", `/allocations/${allocation.allocationId}`, undefined, {
    "If-Match": `"v${allocation.version}"`,
  });
}

export function fetchPlanDraft(portfolioId: string): Promise<PlanDraft> {
  return apiFetch(`/portfolios/${portfolioId}/plan-draft`);
}

export function savePlanDraft(portfolioId: string, version: number, input: PlanDraftInput): Promise<PlanDraft> {
  return apiSend("PUT", `/portfolios/${portfolioId}/plan-draft`, input, { "If-Match": `"draft-v${version}"` });
}

export function publishPlan(
  portfolioId: string,
  draftVersion: number,
): Promise<{ planVersionId: string; versionNumber: number; effectiveFrom: string; recalculationRequestId: string | null }> {
  return apiSend("POST", `/portfolios/${portfolioId}/plans`, undefined, {
    "If-Match": `"draft-v${draftVersion}"`,
    "Idempotency-Key": idempotencyKey(),
  });
}

export async function listPlans(portfolioId: string): Promise<PlanSummary[]> {
  return (await apiFetch<Page<PlanSummary>>(`/portfolios/${portfolioId}/plans`)).items;
}

export function fetchPlan(portfolioId: string, versionNumber: number): Promise<PlanDetail> {
  return apiFetch(`/portfolios/${portfolioId}/plans/${versionNumber}`);
}

export function fetchThesisReport(portfolioId: string, versionNumber: number): Promise<ThesisReport> {
  return apiFetch(`/portfolios/${portfolioId}/plans/${versionNumber}/report`);
}

export async function listReviews(portfolioId: string): Promise<Review[]> {
  return (await apiFetch<Page<Review>>(`/portfolios/${portfolioId}/reviews`)).items;
}

export function addReview(
  portfolioId: string,
  input: {
    decision: ReviewDecision;
    supportingEvidenceMarkdown?: string;
    opposingEvidenceMarkdown?: string;
    nextCheckAt?: string | null;
    correctionOfReviewId?: string | null;
  },
): Promise<Review> {
  return apiSend("POST", `/portfolios/${portfolioId}/reviews`, input, { "Idempotency-Key": idempotencyKey() });
}

export async function listSnapshots(portfolioId: string): Promise<Snapshot[]> {
  return (await apiFetch<Page<Snapshot>>(`/portfolios/${portfolioId}/snapshots`)).items;
}

// --- 수익률 그래프 (REST_API 2.3, SPEC 9장, ADR 0041) ---

export type ReturnInterval = "DAY" | "WEEK" | "MONTH";
export type ReturnRange = "ONE_MONTH" | "THREE_MONTHS" | "ONE_YEAR" | "ALL";
/** 종합(전 종목, 전날까지)·국장(국내 종목만)·미장(미국 종목만). */
export type ReturnMarket = "ALL" | "KR" | "US";

/** 매수·매도는 symbol·name·quantity, 입금·출금은 currency·amount만 있다. */
export interface ReturnEvent {
  type: "BUY" | "SELL" | "CASH_IN" | "CASH_OUT";
  tradeDate: string;
  symbol: string | null;
  name: string | null;
  quantity: string | null;
  currency: string | null;
  amount: string | null;
}

/**
 * date는 그 기간의 마지막 거래일, periodStart는 그 기간의 첫 날. 수익률은 % 단위 문자열이다.
 * openPct·highPct·lowPct는 캔들용이고 cumulativeReturnPct(종가)와 같은 기준의 누적 값이다.
 */
export interface ReturnPoint {
  date: string;
  periodStart: string;
  returnPct: string;
  cumulativeReturnPct: string;
  openPct: string;
  highPct: string;
  lowPct: string;
  events: ReturnEvent[];
  moreEventCount: number;
}

/**
 * 매입가 기준 점. returnPct는 매입가 대비 %, returnChangePp는 그 기간의 변화(%p).
 * profit = unrealizedProfit(평가 손익) + realizedProfit(누적 확정 손익). 통화는 PortfolioReturns.profitCurrency.
 */
export interface OwnedReturnPoint {
  date: string;
  periodStart: string;
  returnPct: string;
  returnChangePp: string;
  profit: string;
  profitChange: string;
  unrealizedProfit: string;
  realizedProfit: string;
  events: ReturnEvent[];
  moreEventCount: number;
}

export interface PortfolioReturns {
  interval: ReturnInterval;
  range: ReturnRange;
  market: ReturnMarket;
  from: string;
  to: string;
  /** 기준가(가격 흐름). 추가 매수의 영향을 받지 않는다. */
  points: ReturnPoint[];
  /** 매입가 기준 수익률·수익금. */
  ownPoints: OwnedReturnPoint[];
  /** 종합·국장은 KRW, 미장은 USD. */
  profitCurrency: string;
  excludedInstrumentCount: number;
  priceSource: "MOCK" | "LIVE" | "MIXED" | null;
}

export function fetchPortfolioReturns(
  portfolioId: string,
  interval: ReturnInterval,
  range: ReturnRange,
  market: ReturnMarket,
): Promise<PortfolioReturns> {
  return apiFetch(`/portfolios/${portfolioId}/returns?interval=${interval}&range=${range}&market=${market}`);
}
