// 추가 리포트·태그 API (REST_API 2.3). 목록 쿼리 이름은 화면 주소의 쿼리와 같다(필터가 URL에 남는다).
import { randomUuid } from "./uuid";
import { apiFetch, apiSend } from "./client";
import type { TagSuggestion } from "../shared/TagSearch";
import type { OutlineEntry } from "./portfolios";

export type ReportStatus = "ACTIVE" | "ARCHIVED";
/** PUBLIC이면 다른 회원도 최신 발행본을 본다. */
export type ReportVisibility = "PRIVATE" | "PUBLIC";
export type ReportSort = "-publishedAt" | "-updatedAt" | "title";
export type TagMatch = "ALL" | "ANY";
export type ReportTemplate = "ANALYSIS" | "REVIEW" | "BLANK";

export interface ReportTag {
  tagId: string;
  name: string;
  reportCount?: number | null;
  version?: number | null;
}

export interface ReportInstrument {
  instrumentId: string;
  symbol: string;
  name: string;
  market: string;
}

/** 목록 항목이자 리포트 메타. 본문·목차는 없다. */
export interface ReportItem {
  reportId: string;
  portfolioId: string;
  portfolioName: string;
  title: string;
  summary: string | null;
  tags: ReportTag[];
  instruments: ReportInstrument[];
  latestRevisionNumber: number | null;
  latestPublishedAt: string | null;
  planVersionNumberAtPublish: number | null;
  hasUnpublishedDraft: boolean;
  status: ReportStatus;
  visibility: ReportVisibility;
  /** 운영자가 숨기면 공개해도 남에게 보이지 않는다. */
  hiddenByOperator: boolean;
  updatedAt: string;
  version: number;
}

export interface PinnedThesis {
  portfolioId: string;
  versionNumber: number;
  title: string;
  summary: string | null;
  effectiveFrom: string;
  readingMinutes: number;
}

export interface ReportList {
  pinned: PinnedThesis | null;
  items: ReportItem[];
  nextCursor: string | null;
  prevCursor: string | null;
}

export interface ReportRevision {
  revisionNumber: number;
  publishedAt: string;
  title: string;
  summary: string | null;
  bodyMarkdown: string;
  outline: OutlineEntry[];
  readingMinutes: number;
  planVersionNumberAtPublish: number | null;
  previousRevisionNumber: number | null;
  nextRevisionNumber: number | null;
}

export interface ReportDetail {
  report: ReportItem;
  /** 발행본이 없으면 null(초안 미리보기만 된다). */
  latestRevision: ReportRevision | null;
}

export interface ReportDraft {
  version: number;
  baseRevisionNumber: number | null;
  reportTitle: string | null;
  reportSummary: string | null;
  bodyMarkdown: string | null;
  aiWritten: boolean;
  updatedAt: string;
}

/** 목록 조건. 화면 주소의 쿼리와 API 쿼리가 같은 이름을 쓴다. */
export interface ReportListParams {
  tags: string[];
  tagMatch: TagMatch;
  instrumentId: string | null;
  status: ReportStatus;
  sort: ReportSort;
  limit: 10 | 20 | 50;
  portfolioIds: string[];
  cursor: string | null;
}

export function reportListQuery(params: ReportListParams): string {
  const query = new URLSearchParams();
  params.portfolioIds.forEach((id) => query.append("portfolioId", id));
  params.tags.forEach((id) => query.append("tag", id));
  if (params.tags.length > 0 && params.tagMatch !== "ALL") {
    query.set("tagMatch", params.tagMatch);
  }
  if (params.instrumentId) {
    query.set("instrumentId", params.instrumentId);
  }
  if (params.status !== "ACTIVE") {
    query.set("status", params.status);
  }
  if (params.sort !== "-publishedAt") {
    query.set("sort", params.sort);
  }
  if (params.limit !== 20) {
    query.set("limit", String(params.limit));
  }
  if (params.cursor) {
    query.set("cursor", params.cursor);
  }
  return query.toString();
}

const SORTS: ReportSort[] = ["-publishedAt", "-updatedAt", "title"];

/** 주소의 쿼리를 목록 조건으로 읽는다. 모르는 값은 기본값으로 둔다(서버가 다시 검증한다). */
export function reportListParams(search: URLSearchParams): ReportListParams {
  const sort = search.get("sort") as ReportSort | null;
  const limit = Number(search.get("limit"));
  return {
    tags: search.getAll("tag"),
    tagMatch: search.get("tagMatch") === "ANY" ? "ANY" : "ALL",
    instrumentId: search.get("instrumentId"),
    status: search.get("status") === "ARCHIVED" ? "ARCHIVED" : "ACTIVE",
    sort: sort !== null && SORTS.includes(sort) ? sort : "-publishedAt",
    limit: limit === 10 || limit === 50 ? limit : 20,
    portfolioIds: search.getAll("portfolioId"),
    cursor: search.get("cursor"),
  };
}

function idempotencyKey(): string {
  return randomUuid();
}

const MERGE_PATCH = "application/merge-patch+json";

function withQuery(path: string, query: string): string {
  return query ? `${path}?${query}` : path;
}

export function listPortfolioReports(portfolioId: string, params: ReportListParams): Promise<ReportList> {
  return apiFetch(withQuery(`/portfolios/${portfolioId}/reports`, reportListQuery({ ...params, portfolioIds: [] })));
}

export function listAllReports(params: ReportListParams): Promise<ReportList> {
  return apiFetch(withQuery("/reports", reportListQuery(params)));
}

/** 공개 리포트의 목록 항목. 작성자는 닉네임으로만 드러난다. */
export interface SharedReport {
  reportId: string;
  title: string;
  summary: string | null;
  portfolioName: string;
  author: { publicProfileId: string; nickname: string };
  mine: boolean;
  tags: string[];
  instruments: ReportInstrument[];
  publishedAt: string;
}

export interface SharedReportList {
  items: SharedReport[];
  nextCursor: string | null;
  prevCursor: string | null;
}

export interface SharedReportDetail {
  report: SharedReport;
  bodyMarkdown: string;
  outline: OutlineEntry[];
  readingMinutes: number;
}

export interface SharedReportParams {
  /** 포트폴리오 이름이나 리포트 제목. */
  q: string | null;
  tag: string | null;
  instrumentId: string | null;
  sort: "-publishedAt" | "title";
  cursor: string | null;
}

export function sharedReportQuery(params: SharedReportParams): string {
  const query = new URLSearchParams();
  for (const name of ["q", "tag", "instrumentId", "cursor"] as const) {
    const value = params[name];
    if (value) {
      query.set(name, value);
    }
  }
  if (params.sort !== "-publishedAt") {
    query.set("sort", params.sort);
  }
  return query.toString();
}

export function sharedReportParams(search: URLSearchParams): SharedReportParams {
  return {
    q: search.get("q"),
    tag: search.get("tag"),
    instrumentId: search.get("instrumentId"),
    sort: search.get("sort") === "title" ? "title" : "-publishedAt",
    cursor: search.get("cursor"),
  };
}

export function listSharedReports(params: SharedReportParams): Promise<SharedReportList> {
  return apiFetch(withQuery("/shared-reports", sharedReportQuery(params)));
}

export function fetchSharedReport(reportId: string): Promise<SharedReportDetail> {
  return apiFetch(`/shared-reports/${reportId}`);
}

export function createReport(
  portfolioId: string,
  input: { template: ReportTemplate; tags: string[]; instrumentIds: string[] },
): Promise<ReportDetail> {
  return apiSend("POST", `/portfolios/${portfolioId}/reports`, input, { "Idempotency-Key": idempotencyKey() });
}

export function fetchReport(reportId: string, revision?: number | null): Promise<ReportDetail> {
  return apiFetch(`/reports/${reportId}${revision ? `?revision=${revision}` : ""}`);
}

export function updateReport(
  report: Pick<ReportItem, "reportId" | "version">,
  changes: { tags?: string[]; instrumentIds?: string[]; status?: ReportStatus; visibility?: ReportVisibility },
): Promise<ReportDetail> {
  return apiSend("PATCH", `/reports/${report.reportId}`, changes, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${report.version}"`,
  });
}

export function deleteReport(report: Pick<ReportItem, "reportId" | "version">): Promise<void> {
  return apiSend("DELETE", `/reports/${report.reportId}`, undefined, { "If-Match": `"v${report.version}"` });
}

export function fetchReportDraft(reportId: string): Promise<ReportDraft> {
  return apiFetch(`/reports/${reportId}/draft`);
}

export function saveReportDraft(
  reportId: string,
  version: number,
  input: { reportTitle: string | null; reportSummary: string | null; bodyMarkdown: string; baseRevisionNumber?: number },
): Promise<ReportDraft> {
  return apiSend("PUT", `/reports/${reportId}/draft`, input, { "If-Match": `"draft-v${version}"` });
}

export function publishReport(
  reportId: string,
  draftVersion: number,
): Promise<{ reportId: string; revisionNumber: number; publishedAt: string; planVersionNumberAtPublish: number | null }> {
  return apiSend("POST", `/reports/${reportId}/revisions`, undefined, {
    "If-Match": `"draft-v${draftVersion}"`,
    "Idempotency-Key": idempotencyKey(),
  });
}

/** 자동 완성: 볼 수 있는 공개 리포트의 태그, 많이 쓰인 순. */
export async function listSharedTags(text: string): Promise<TagSuggestion[]> {
  const page = await apiFetch<{ items: { name: string; reportCount: number }[] }>(
    `/shared-report-tags${text ? `?q=${encodeURIComponent(text)}` : ""}`,
  );
  return page.items.map((tag) => ({ name: tag.name, count: tag.reportCount }));
}

export async function listTags(query?: string): Promise<ReportTag[]> {
  const page = await apiFetch<{ items: ReportTag[] }>(`/report-tags${query ? `?q=${encodeURIComponent(query)}` : ""}`);
  return page.items;
}

export function renameTag(tag: { tagId: string; version: number }, name: string): Promise<ReportTag> {
  return apiSend("PATCH", `/report-tags/${tag.tagId}`, { name }, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${tag.version}"`,
  });
}

export function deleteTag(tag: { tagId: string; version: number }): Promise<void> {
  return apiSend("DELETE", `/report-tags/${tag.tagId}`, undefined, { "If-Match": `"v${tag.version}"` });
}
