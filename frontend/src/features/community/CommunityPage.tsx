import { useInfiniteQuery } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { type Badge, listPostTags, listPosts } from "../../api/community";
import { formatDate, formatDateTime } from "../../shared/format";
import { TagSearch } from "../../shared/TagSearch";
import { errorMessage } from "../auth/formHelpers";
import { useMe } from "../auth/useMe";

export const POSTS_KEY = ["posts"] as const;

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

/** S11 커뮤니티 목록: 자동 완성되는 태그 검색, 제목·본문 검색, 최신순. 조건은 주소에 남는다. 로그인 회원만 본다. */
export function CommunityPage() {
  const [search, setSearch] = useSearchParams();
  const tag = search.get("tag");
  const q = search.get("q");
  const restrictedUntil = useRestrictedUntil();
  const posts = useInfiniteQuery({
    queryKey: [...POSTS_KEY, tag, q],
    queryFn: ({ pageParam }) => listPosts({ tag, q, cursor: pageParam }),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.nextCursor,
    retry: false,
  });
  const find = (next: Conditions) => {
    const params = new URLSearchParams();
    if (next.tag) {
      params.set("tag", next.tag);
    }
    if (next.q) {
      params.set("q", next.q);
    }
    setSearch(params);
  };
  const filtering = tag !== null || q !== null;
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
        {/* 주소가 바뀌면(뒤로 가기, 태그 칩) 입력칸도 그 값으로 다시 연다. */}
        <SearchForm key={`${tag ?? ""}|${q ?? ""}`} current={{ tag, q }} onSearch={find} />
        {filtering && (
          <button type="button" className="link" onClick={() => find({ tag: null, q: null })}>
            검색 지우기
          </button>
        )}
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
        <p className="empty">{filtering ? "검색 결과가 없습니다." : "아직 글이 없습니다."}</p>
      )}
      {items.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">제목</th>
                <th scope="col">종목</th>
                <th scope="col">태그</th>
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
                    <Link to={`/community/posts/${post.postId}`}>{post.title}</Link>
                  </td>
                  <td>{post.instrument?.name ?? "–"}</td>
                  <td>
                    {post.tags.map((name) => (
                      <button key={name} type="button" className="link chip" onClick={() => find({ tag: name, q })}>
                        #{name}
                      </button>
                    ))}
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

interface Conditions {
  tag: string | null;
  q: string | null;
}

function SearchForm({ current, onSearch }: { current: Conditions; onSearch: (next: Conditions) => void }) {
  const [tag, setTag] = useState(current.tag ?? "");
  const [text, setText] = useState(current.q ?? "");
  const submit = (event: FormEvent) => {
    event.preventDefault();
    onSearch({ tag: tag.trim() || null, q: text.trim() || null });
  };
  return (
    <form onSubmit={submit} className="inline" role="search" aria-label="태그·글 검색">
      <TagSearch
        value={tag}
        onChange={setTag}
        onPick={(name) => onSearch({ tag: name, q: text.trim() || null })}
        scope="post-tags"
        load={listPostTags}
      />
      <input aria-label="제목·본문 검색" placeholder="제목·본문 (2자 이상)" value={text} onChange={(event) => setText(event.target.value)} />
      <button type="submit" className="secondary">
        검색
      </button>
    </form>
  );
}
