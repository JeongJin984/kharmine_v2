// 계좌·거래·자산·시세 API (REST_API 2.2). 금액·수량은 서버가 준 Decimal 문자열을 그대로 다룬다.
// 화면에서 금액을 계산하지 않는다(초안 입력 검증 제외).
import { apiFetch, apiSend } from "./client";

export interface Account {
  id: string;
  name: string;
  institutionLabel: string | null;
  memo: string | null;
  tradeAffectsCashDefault: boolean;
  status: "ACTIVE" | "ARCHIVED";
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
  institutionLabel: string | null;
  kind: "SECURITY" | "CASH";
  instrumentId: string | null;
  symbol: string | null;
  instrumentName: string | null;
  market: string | null;
  currency: string;
  quantity: string;
  averageCost: string | null;
  price: string | null;
  priceAsOf: string | null;
  fxRate: string | null;
  valueKrw: string | null;
  calculationStatus: CalculationStatus;
  freshness: Freshness;
  priceSource: PriceSource | null;
  lastEntryDate: string | null;
  /** 활성 배정. 미배정이면 모두 null. */
  allocationId: string | null;
  portfolioId: string | null;
  portfolioName: string | null;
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

export type RefreshScope = "DASHBOARD" | "ASSETS" | "ACCOUNT" | "PORTFOLIO";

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
  return crypto.randomUUID();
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
  allocationStatus?: "ALLOCATED" | "UNALLOCATED";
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

export function previewTransaction(
  input: TransactionInput,
): Promise<{ resultingQuantity: string | null; resultingCash: string | null; cashCurrency: string | null }> {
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
