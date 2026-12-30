// 커뮤니티·차단·라벨 공개 설정 API (REST_API 2.4).
// 작성자는 공개 프로필 ID와 닉네임으로만 온다. 라벨에는 문구·기준 안내·계산 시각·데모 여부만 있고 금액·수량·비중은 없다.
import { randomUuid } from "./uuid";
import { apiFetch, apiSend } from "./client";
import type { TagSuggestion } from "../shared/TagSearch";

export type ContentStatus = "VISIBLE" | "HIDDEN" | "DELETED";
export type ReportReason = "SPAM" | "ABUSE" | "PERSONAL_INFO" | "OTHER";

export interface Author {
  publicProfileId: string;
  nickname: string;
}

/** 보유 라벨. 사용자가 입력한 기록 기준이며 서비스가 확인한 것이 아니다. */
export interface Badge {
  code: "HOLDING_DECLARED" | "HIGH_WEIGHT_DECLARED";
  text: string;
  tooltip: string;
  calculatedAt: string;
  demo: boolean;
}

export interface Post {
  postId: string;
  tags: string[];
  /** 종목을 단 글에만 있다. 보유 라벨은 이런 글과 그 댓글에만 붙는다. */
  instrument: { instrumentId: string; symbol: string; name: string } | null;
  /** 차단한 작성자의 글이면 null. */
  title: string | null;
  /** 목록에서는 null. */
  bodyMarkdown: string | null;
  status: ContentStatus;
  author: Author;
  badges: Badge[];
  commentCount: number;
  createdAt: string;
  editedAt: string | null;
  mine: boolean;
  blockedAuthor: boolean;
  version: number;
}

export interface Comment {
  commentId: string;
  postId: string;
  parentCommentId: string | null;
  /** 삭제됐거나 볼 수 없으면 null(자리만 남는다). */
  bodyMarkdown: string | null;
  status: ContentStatus;
  author: Author | null;
  badges: Badge[];
  createdAt: string;
  editedAt: string | null;
  mine: boolean;
  blockedAuthor: boolean;
  version: number;
}

export interface Block {
  publicProfileId: string;
  nickname: string;
  blockedAt: string;
}

export interface BadgePreferences {
  enabled: boolean;
  hiddenInstrumentIds: string[];
  version: number;
}

interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

function idempotencyKey(): string {
  return randomUuid();
}

const MERGE_PATCH = "application/merge-patch+json";

export function listPosts(params: {
  tag?: string | null;
  instrumentId?: string | null;
  q?: string | null;
  cursor?: string | null;
}): Promise<Page<Post>> {
  const query = new URLSearchParams();
  if (params.tag) {
    query.set("tag", params.tag);
  }
  if (params.instrumentId) {
    query.set("instrumentId", params.instrumentId);
  }
  if (params.q) {
    query.set("q", params.q);
  }
  if (params.cursor) {
    query.set("cursor", params.cursor);
  }
  const suffix = query.toString();
  return apiFetch(`/posts${suffix ? `?${suffix}` : ""}`);
}

/** 자동 완성: 피드에 보이는 글의 태그, 많이 쓰인 순. */
export async function listPostTags(text: string): Promise<TagSuggestion[]> {
  const page = await apiFetch<{ items: { name: string; postCount: number }[] }>(
    `/post-tags${text ? `?q=${encodeURIComponent(text)}` : ""}`,
  );
  return page.items.map((tag) => ({ name: tag.name, count: tag.postCount }));
}

export function fetchPost(postId: string): Promise<Post> {
  return apiFetch(`/posts/${postId}`);
}

export function createPost(input: {
  tags: string[];
  instrumentId?: string | null;
  title: string;
  bodyMarkdown: string;
}): Promise<Post> {
  return apiSend("POST", "/posts", input, { "Idempotency-Key": idempotencyKey() });
}

export function updatePost(
  post: Pick<Post, "postId" | "version">,
  changes: { title: string; bodyMarkdown: string; tags: string[] },
): Promise<Post> {
  return apiSend("PATCH", `/posts/${post.postId}`, changes, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${post.version}"`,
  });
}

export function deletePost(postId: string): Promise<void> {
  return apiSend("DELETE", `/posts/${postId}`);
}

export function listComments(postId: string, cursor?: string | null): Promise<Page<Comment>> {
  return apiFetch(`/posts/${postId}/comments?limit=100${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`);
}

export function createComment(postId: string, bodyMarkdown: string, parentCommentId?: string | null): Promise<Comment> {
  return apiSend("POST", `/posts/${postId}/comments`, { bodyMarkdown, parentCommentId: parentCommentId ?? null }, {
    "Idempotency-Key": idempotencyKey(),
  });
}

export function updateComment(comment: Pick<Comment, "commentId" | "version">, bodyMarkdown: string): Promise<Comment> {
  return apiSend("PATCH", `/comments/${comment.commentId}`, { bodyMarkdown }, {
    "Content-Type": MERGE_PATCH,
    "If-Match": `"v${comment.version}"`,
  });
}

export function deleteComment(commentId: string): Promise<void> {
  return apiSend("DELETE", `/comments/${commentId}`);
}

export function reportContent(input: {
  targetType: "POST" | "COMMENT";
  targetId: string;
  reasonCode: ReportReason;
  description?: string;
}): Promise<{ reportId: string; status: string }> {
  return apiSend("POST", "/community-reports", input, { "Idempotency-Key": idempotencyKey() });
}

export async function listBlocks(): Promise<Block[]> {
  return (await apiFetch<Page<Block>>("/me/blocks")).items;
}

export function blockUser(publicProfileId: string): Promise<void> {
  return apiSend("PUT", `/me/blocks/${publicProfileId}`);
}

export function unblockUser(publicProfileId: string): Promise<void> {
  return apiSend("DELETE", `/me/blocks/${publicProfileId}`);
}

export function fetchBadgePreferences(): Promise<BadgePreferences> {
  return apiFetch("/me/badge-preferences");
}

export function saveBadgePreferences(
  current: Pick<BadgePreferences, "version">,
  input: { enabled: boolean; hiddenInstrumentIds: string[] },
): Promise<BadgePreferences> {
  return apiSend("PUT", "/me/badge-preferences", input, { "If-Match": `"v${current.version}"` });
}
