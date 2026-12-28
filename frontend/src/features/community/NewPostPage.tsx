import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useNavigate } from "react-router";
import { type BoardType, createPost } from "../../api/community";
import { type Instrument, searchInstruments } from "../../api/ledger";
import { formatDateTime } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { BOARD_LABEL, POSTS_KEY, useRestrictedUntil } from "./CommunityPage";

/** S12 글쓰기. 종목 게시판 글에는 종목이 필수다. 포트폴리오·투자 논리 리포트는 자동으로 들어가지 않는다. */
export function NewPostPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const restrictedUntil = useRestrictedUntil();
  const [board, setBoard] = useState<BoardType>("GENERAL");
  const [instrument, setInstrument] = useState<Instrument | null>(null);
  const [query, setQuery] = useState("");
  const [title, setTitle] = useState("");
  const [body, setBody] = useState("");
  const results = useQuery({
    queryKey: ["instruments", query],
    queryFn: () => searchInstruments(query),
    enabled: board === "INSTRUMENT" && query.trim() !== "",
  });
  const create = useMutation({
    mutationFn: () =>
      createPost({ boardType: board, instrumentId: board === "INSTRUMENT" ? instrument?.id : null, title, bodyMarkdown: body }),
    onSuccess: async (created) => {
      await queryClient.invalidateQueries({ queryKey: POSTS_KEY });
      await navigate(`/community/posts/${created.postId}`, { replace: true });
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    create.mutate();
  };

  if (restrictedUntil) {
    return (
      <main>
        <h1>글쓰기</h1>
        <p className="form-info" role="status">
          커뮤니티 이용 제한 중입니다. {formatDateTime(restrictedUntil)}까지 글과 댓글을 쓸 수 없습니다.
        </p>
        <p>
          <Link to="/community">커뮤니티로</Link>
        </p>
      </main>
    );
  }
  return (
    <main>
      <h1>글쓰기</h1>
      <form onSubmit={submit} aria-label="글쓰기">
        <fieldset>
          <legend>게시판</legend>
          {(Object.keys(BOARD_LABEL) as BoardType[]).map((type) => (
            <label key={type} className="inline">
              <input type="radio" name="board" checked={board === type} onChange={() => setBoard(type)} /> {BOARD_LABEL[type]}
            </label>
          ))}
        </fieldset>
        {board === "INSTRUMENT" && (
          <div>
            {instrument ? (
              <p className="picked">
                종목: {instrument.name} ({instrument.symbol}){" "}
                <button type="button" className="link" onClick={() => setInstrument(null)}>
                  바꾸기
                </button>
              </p>
            ) : (
              <>
                <label>
                  종목 (종목 게시판은 필수)
                  <input value={query} placeholder="종목명 또는 코드" onChange={(event) => setQuery(event.target.value)} />
                </label>
                {results.data && query.trim() !== "" && (
                  <ul className="choices">
                    {results.data.length === 0 && <li className="muted">찾는 종목이 없습니다.</li>}
                    {results.data.slice(0, 8).map((candidate) => (
                      <li key={candidate.id}>
                        <button type="button" className="link" onClick={() => setInstrument(candidate)}>
                          {candidate.name} ({candidate.symbol}) · {candidate.market}
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </>
            )}
          </div>
        )}
        <label>
          제목 (1~120자)
          <input value={title} maxLength={120} onChange={(event) => setTitle(event.target.value)} required />
        </label>
        <label>
          본문 (Markdown, 20,000자까지)
          <textarea rows={14} value={body} onChange={(event) => setBody(event.target.value)} required />
        </label>
        <p className="hint">
          비공개 포트폴리오 내용과 투자 논리 리포트는 자동으로 들어가지 않습니다. 계좌번호·잔액 같은 개인 정보는 쓰지 마세요.
        </p>
        <div className="actions">
          <Link to="/community">취소</Link>
          <button type="submit" disabled={create.isPending || (board === "INSTRUMENT" && instrument === null)}>
            게시
          </button>
        </div>
        {create.isError && (
          <p className="form-error" role="alert">
            {errorMessage(create.error)}
          </p>
        )}
      </form>
    </main>
  );
}
