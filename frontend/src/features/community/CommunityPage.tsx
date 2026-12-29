import { useInfiniteQuery } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { type Badge, type BoardType, listPosts } from "../../api/community";
import { formatDate, formatDateTime } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { useMe } from "../auth/useMe";

export const POSTS_KEY = ["posts"] as const;

export const BOARD_LABEL: Record<BoardType, string> = {
  GENERAL: "자유",
  INSTRUMENT: "종목",
  THESIS: "투자 논리",
};

/**
 * 보유 라벨. 문구는 서버가 준 그대로 쓰고, "본인 입력 기준, 확인되지 않음"과 계산일을 항상 함께 보여 준다.
 * 서비스가 보유를 확인한 것이 아니다. 모의 시세로 계산한 라벨에는 "데모"를 붙인다.
 */
export function BadgeList({ badges }: { badges: Badge[] }) {
  if (badges.length === 0) {
    return null;
  }
  return (
    <span className="badges">
      {badges.map((badge) => (
        <span key={badge.code} className="chip" title={`${badge.tooltip} · ${formatDate(badge.calculatedAt)} 계산`}>
          {badge.text}
          {badge.demo && " · 데모"}
          <span className="visually-hidden">
            {" "}
            ({badge.tooltip}, {formatDate(badge.calculatedAt)} 계산)
          </span>
        </span>
      ))}
    </span>
  );
}

/** 커뮤니티 제한 중이면 그 종료 시각, 아니면 null. 화면 안내용이고 실제 차단은 서버가 한다. */
export function useRestrictedUntil(): string | null {
  const me = useMe();
  const until = me.data?.communityRestrictedUntil ?? null;
  return until !== null && new Date(until).getTime() > Date.now() ? until : null;
}

/** S11 커뮤니티 목록: 게시판 탭, 검색, 최신순. 로그인 회원만 본다. */
export function CommunityPage() {
  const [search, setSearch] = useSearchParams();
  const board = (search.get("boardType") as BoardType | null) ?? null;
  const q = search.get("q");
  const [text, setText] = useState(q ?? "");
  const restrictedUntil = useRestrictedUntil();
  const posts = useInfiniteQuery({
    queryKey: [...POSTS_KEY, board, q],
    queryFn: ({ pageParam }) => listPosts({ boardType: board, q, cursor: pageParam }),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor,
    retry: false,
  });

  const change = (next: { boardType?: BoardType | null; q?: string | null }) => {
    const params = new URLSearchParams();
    const nextBoard = next.boardType === undefined ? board : next.boardType;
    const nextQuery = next.q === undefined ? q : next.q;
    if (nextBoard) {
      params.set("boardType", nextBoard);
    }
    if (nextQuery) {
      params.set("q", nextQuery);
    }
    setSearch(params);
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    change({ q: text.trim() === "" ? null : text.trim() });
  };
  const items = posts.data?.pages.flatMap((page) => page.items) ?? [];

  return (
    <main>
      <div className="title-with-action">
        <h1>커뮤니티</h1>
        {!restrictedUntil && (
          <Link to="/community/new" className="button">
            글쓰기
          </Link>
        )}
      </div>
      <p className="muted">로그인 회원만 볼 수 있습니다. 투자 추천이나 순위가 아닙니다. 글쓴이는 닉네임으로만 보입니다.</p>
      {restrictedUntil && (
        <p className="form-info" role="status">
          {formatDateTime(restrictedUntil)}까지 글·댓글 작성이 제한됩니다. 삭제·신고·차단은 할 수 있습니다.
        </p>
      )}
      <div className="toolbar bar">
        <form onSubmit={submit} className="inline" role="search">
          <input aria-label="제목·본문 검색" placeholder="검색 (2자 이상)" value={text} onChange={(event) => setText(event.target.value)} />
          <button type="submit" className="secondary">
            검색
          </button>
        </form>
      </div>
      <div role="tablist" aria-label="게시판" className="tabs">
        <button type="button" role="tab" aria-selected={board === null} onClick={() => change({ boardType: null })}>
          전체
        </button>
        {(Object.keys(BOARD_LABEL) as BoardType[]).map((type) => (
          <button key={type} type="button" role="tab" aria-selected={board === type} onClick={() => change({ boardType: type })}>
            {BOARD_LABEL[type]}
          </button>
        ))}
      </div>

      {posts.isPending && <p role="status">불러오는 중…</p>}
      {posts.isError && (
        <p className="form-error" role="alert">
          {errorMessage(posts.error)}{" "}
          <button type="button" className="link" onClick={() => void posts.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {posts.data && items.length === 0 && (
        <p className="empty">{q ? "검색 결과가 없습니다." : "아직 글이 없습니다."}</p>
      )}
      {items.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">게시판</th>
                <th scope="col">제목</th>
                <th scope="col">작성자</th>
                <th scope="col" className="num">
                  댓글
                </th>
                <th scope="col">작성</th>
              </tr>
            </thead>
            <tbody>
              {items.map((post) => (
                <tr key={post.postId}>
                  <td>
                    {BOARD_LABEL[post.boardType]}
                    {post.instrument && ` · ${post.instrument.name}`}
                  </td>
                  <td>
                    <Link to={`/community/posts/${post.postId}`}>{post.title}</Link>
                  </td>
                  <td>
                    {post.author.nickname} <BadgeList badges={post.badges} />
                  </td>
                  <td className="num">{post.commentCount}</td>
                  <td>{formatDateTime(post.createdAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {posts.hasNextPage && (
        <p className="actions">
          <button type="button" className="secondary" disabled={posts.isFetchingNextPage} onClick={() => void posts.fetchNextPage()}>
            더 보기
          </button>
        </p>
      )}
      <p className="muted">차단한 사용자의 글은 목록에 나오지 않습니다. 라벨은 본인 입력 기준이며 확인된 것이 아닙니다.</p>
    </main>
  );
}
