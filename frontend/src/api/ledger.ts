// 계좌·거래·자산·시세 API (REST_API 2.2). 금액·수량은 서버가 준 Decimal 문자열을 그대로 다룬다.
// 화면에서 금액을 계산하지 않는다(초안 입력 검증 제외).
import { randomUuid } from "./uuid";
import { apiFetch, apiSend } from "./client";

/** REAL은 증권사에서 불러온 실물, VIRTUAL은 직접 만든 가상 계좌. */
export type AccountKind = "REAL" | "VIRTUAL";
/** 담긴 자산의 계좌 구분. MIXED는 섞기를 막기 전에 이미 섞인 것이다. */
export type PortfolioKind = AccountKind | "MIXED";

export interface Account {
  id: string;
  name: string;
  institutionLabel: string | null;
  memo: string | null;
  tradeAffectsCashDefault: boolean;
  status: "ACTIVE" | "ARCHIVED";
  kind: AccountKind;
  version: number;
  createdAt: string;
}

export interface Instrument {
  id: string;
  market: string;
  symbol: string;
  name: string;
  currency: string;
  assetType: string;
  fractionalAllowed: boolean;
}

export type EntryType =
  | "OPENING_POSITION"
  | "BUY"
  | "SELL"
  | "CASH_IN"
  | "CASH_OUT"
  | "DIVIDEND"
  | "FEE"
  | "TAX"
  | "ADJUSTMENT";

export interface TransactionInput {
  accountId: string;
  entryType: EntryType;
  tradeDate: string;
  instrumentId?: string;
  currency: string;
  quantity?: string;
  unitPrice?: string;
  feeAmount?: string;
  taxAmount?: string;
  cashAmount?: string;
  affectsCash?: boolean;
  /** 새 매수에서 현금이 모자라면 모자란 만큼 입금을 함께 기록한다. */
  depositShortfall?: boolean;
  /** 나눠 배정한 자산이 줄 때 어느 배정에서 얼마를 줄일지. */
  allocationReductions?: { allocationId: string; quantity: string }[];
  /** 매수·입금한 만큼을 바로 담을 포트폴리오. portfolioQuantity를 주면 몫을 그 수량으로 맞춘다. */
  portfolioId?: string;
  portfolioQuantity?: string;
  /** 산 계좌가 아닌 이 계좌의 보유분에서 나머지를 담는다. */
  portfolioRestAccountId?: string;
  /** 다른 포트폴리오의 전량 배정을 지금 수량으로 고정하는 데 동의했는지. */
  fixWholeAllocation?: boolean;
  adjustmentTarget?: string;
  note?: string;
}

export interface Transaction {
  entryId: string;
  accountId: string;
  revisionNo: number;
  deleted: boolean;
  version: number;
  entryType: EntryType;
  tradeDate: string;
  instrumentId: string | null;
  symbol: string | null;
  instrumentName: string | null;
  currency: string;
  quantity: string | null;
  unitPrice: string | null;
  feeAmount: string | null;
  taxAmount: string | null;
  cashAmount: string | null;
  affectsCash: boolean;
  adjustmentTarget: string | null;
  note: string | null;
  createdAt: string;
  revisedAt: string;
}

export type CalculationStatus = "COMPLETE" | "INCOMPLETE" | "ZERO_VALUE" | "UNSUPPORTED";
export type Freshness = "FRESH" | "STALE" | "MISSING";
export type PriceSource = "MOCK" | "LIVE" | "MIXED";

export interface AssetItem {
  assetSlotId: string;
  accountId: string;
  accountName: string;
  accountKind: AccountKind;
  institutionLabel: string | null;
  kind: "SECURITY" | "CASH";
  instrumentId: string | null;
  symbol: string | null;
  instrumentName: string | null;
  market: string | null;
  currency: string;
  quantity: string;
  /** 이 계좌에 남아 있는 수량의 평균 단가(상장 통화). 현금이거나 모르면 null. */
  averageCost: string | null;
  returnPct: string | null;
  price: string | null;
  priceAsOf: string | null;
  fxRate: string | null;
  valueKrw: string | null;
  calculationStatus: CalculationStatus;
  freshness: Freshness;
  priceSource: PriceSource | null;
  lastEntryDate: string | null;
  allocationStatus: AllocationStatus;
  /** 어느 포트폴리오에도 배정하지 않은 수량·금액. */
  unallocatedQuantity: string;
  /** 활성 배정. 미배정이면 비어 있다. */
  allocations: AssetAllocation[];
}

export type AllocationStatus = "ALLOCATED" | "PARTIAL" | "UNALLOCATED";

export interface AssetAllocation {
  allocationId: string;
  portfolioId: string;
  portfolioName: string;
  /** null이면 전량 배정. */
  quantity: string | null;
}

export interface AssetSummary {
  totalValueKrw: string | null;
  knownValueKrw: string;
  calculationStatus: CalculationStatus;
  freshness: Freshness;
  priceSource: PriceSource | null;
  unknownAssetSlotIds: string[];
}

export interface InstrumentGroup {
  kind: "SECURITY" | "CASH";
  instrumentId: string | null;
  symbol: string | null;
  instrumentName: string | null;
  market: string | null;
  currency: string;
  quantity: string;
  averageCost: string | null;
  returnPct: string | null;
  valuation: AssetSummary;
  accounts: AssetItem[];
}

export interface Assets {
  view: "ACCOUNT" | "INSTRUMENT";
  valuedAt: string;
  items: AssetItem[];
  instruments: InstrumentGroup[];
  filteredSubtotal: AssetSummary;
  unfilteredSummary: AssetSummary;
}

export interface MarketStatus {
  priceSource: "MOCK" | "LIVE";
  lastUpdatedAt: string | null;
  lastFailureAt: string | null;
  freshness: Freshness;
  /** 내 외화 자산의 환율이 오늘 고시된 것이 아니면 그 고시일(YYYY-MM-DD). */
  pastFxRateDate: string | null;
  refreshButtonCooldownSeconds: number;
}

export type RefreshScope = "DASHBOARD" | "ASSETS" | "ACCOUNT" | "PORTFOLIO" | "INSTRUMENT";

export interface InstrumentQuote {
  instrumentId: string;
  currency: string;
  price: string | null;
  priceAsOf: string | null;
  freshness: Freshness;
  priceSource: PriceSource | null;
}

export interface TransactionPreview {
  resultingQuantity: string | null;
  resultingCash: string | null;
  cashCurrency: string | null;
  tradeAmount: string | null;
  cashShortfall: string | null;
  /** 외화가 필요할 때만. 환율을 아직 받지 못했으면 null. */
  cashNeededKrw: string | null;
  fxRate: string | null;
  fxRateAsOf: string | null;
  allocationImpacts: AllocationImpact[];
}

/** 거래로 줄어드는, 나눠 배정된 자산. remainingReduction이 0이어야 저장할 수 있다. */
export interface AllocationImpact {
  assetSlotId: string;
  kind: "SECURITY" | "CASH";
  unallocatedQuantity: string;
  decrease: string;
  remainingReduction: string;
  allocations: (AssetAllocation & { quantity: string })[];
}

export interface Refresh {
  refreshId: string;
  status: "QUEUED" | "RUNNING" | "DONE" | "PARTIAL" | "FAILED";
  targetCount: number;
  updatedCount: number;
  failedCount: number;
  skippedCount: number;
}

interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

/** 같은 요청을 두 번 보내도 한 번만 만들어지도록 요청마다 새 키를 쓴다. */
export function idempotencyKey(): string {
  return randomUuid();
}

export async function listAccounts(status?: "ACTIVE" | "ARCHIVED"): Promise<Account[]> {
  const page = await apiFetch<Page<Account>>(`/accounts${status ? `?status=${status}` : ""}`);
  return page.items;
}

export function createAccount(input: {
  name: string;
  institutionLabel?: string;
  memo?: string;
  tradeAffectsCashDefault: boolean;
}): Promise<Account> {
  return apiSend("POST", "/accounts", input, { "Idempotency-Key": idempotencyKey() });
}

export function updateAccount(account: Account, changes: Partial<Omit<Account, "id" | "version" | "createdAt">>): Promise<Account> {
  return apiSend("PATCH", `/accounts/${account.id}`, changes, {
    "Content-Type": "application/merge-patch+json",
    "If-Match": `"v${account.version}"`,
  });
}

/** 거래 이력까지 지운다. 먼저 비밀번호를 다시 확인해야 한다(reauthenticate). */
export function deleteAccount(account: Account): Promise<void> {
  return apiSend("DELETE", `/accounts/${account.id}`, undefined, { "If-Match": `"v${account.version}"` });
}

export async function searchInstruments(query: string): Promise<Instrument[]> {
  const page = await apiFetch<Page<Instrument>>(`/instruments?limit=20&q=${encodeURIComponent(query)}`);
  return page.items;
}

export interface AssetFilter {
  accountId?: string;
  institutionLabel?: string;
  market?: string;
  currency?: string;
  instrumentId?: string;
  allocationStatus?: AllocationStatus;
}

export function fetchAssets(params: { view?: "ACCOUNT" | "INSTRUMENT" } & AssetFilter = {}): Promise<Assets> {
  const query = new URLSearchParams();
  for (const [name, value] of Object.entries(params)) {
    if (value) {
      query.set(name, value);
    }
  }
  const suffix = query.toString();
  return apiFetch<Assets>(`/assets${suffix ? `?${suffix}` : ""}`);
}

export interface TransactionFilter {
  accountId?: string;
  entryType?: EntryType;
  from?: string;
  to?: string;
}

export function fetchTransactions(params: TransactionFilter & { cursor?: string | null }): Promise<Page<Transaction>> {
  const query = new URLSearchParams({ limit: "20" });
  for (const [name, value] of Object.entries(params)) {
    if (value) {
      query.set(name, value);
    }
  }
  return apiFetch<Page<Transaction>>(`/transactions?${query.toString()}`);
}

export function previewTransaction(input: TransactionInput): Promise<TransactionPreview> {
  return apiSend("POST", "/transactions/previews", input);
}

export function recordTransaction(input: TransactionInput): Promise<unknown> {
  return apiSend("POST", "/transactions", input, { "Idempotency-Key": idempotencyKey() });
}

/** 정정은 새 리비전이다. 그 사이 다른 곳에서 바뀌었으면 412가 온다. */
export function correctTransaction(transaction: Transaction, input: TransactionInput): Promise<unknown> {
  return apiSend("PATCH", `/transactions/${transaction.entryId}`, input, {
    "Content-Type": "application/merge-patch+json",
    "If-Match": `"v${transaction.version}"`,
  });
}

export function deleteTransaction(transaction: Transaction): Promise<void> {
  return apiSend("DELETE", `/transactions/${transaction.entryId}`, undefined, {
    "If-Match": `"v${transaction.version}"`,
  });
}

export async function fetchRevisions(entryId: string): Promise<Transaction[]> {
  const page = await apiFetch<Page<Transaction>>(`/transactions/${entryId}/revisions`);
  return page.items;
}

export function fetchMarketStatus(): Promise<MarketStatus> {
  return apiFetch<MarketStatus>("/market-data/status");
}

export function requestRefresh(scope: RefreshScope, trigger: "PAGE_OPEN" | "BUTTON", targetId?: string): Promise<Refresh> {
  return apiSend("POST", "/market-data/refreshes", targetId ? { scope, trigger, targetId } : { scope, trigger });
}

export function fetchRefresh(refreshId: string): Promise<Refresh> {
  return apiFetch<Refresh>(`/market-data/refreshes/${refreshId}`);
}

const QUOTE_POLL_MS = 700;
const QUOTE_WAIT_MS = 10_000;

/**
 * 고른 종목 하나의 현재가. 갱신을 요청하고(워커가 받는다) 끝나면 저장된 가격을 읽는다.
 * 갱신이 안 되거나 늦어도 저장된 마지막 가격은 돌려준다.
 */
export async function fetchCurrentPrice(instrumentId: string): Promise<InstrumentQuote> {
  try {
    let refresh = await requestRefresh("INSTRUMENT", "PAGE_OPEN", instrumentId);
    const deadline = Date.now() + QUOTE_WAIT_MS;
    while ((refresh.status === "QUEUED" || refresh.status === "RUNNING") && Date.now() < deadline) {
      await new Promise((resolve) => setTimeout(resolve, QUOTE_POLL_MS));
      refresh = await fetchRefresh(refresh.refreshId);
    }
  } catch {
    // 갱신 요청이 거부되거나 실패해도 아래에서 마지막 가격을 읽는다.
  }
  return apiFetch<InstrumentQuote>(`/instruments/${instrumentId}/quote`);
}
