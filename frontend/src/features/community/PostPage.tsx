import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import {
  type Comment,
  type Post,
  type ReportReason,
  blockUser,
  createComment,
  deleteComment,
  deletePost,
  fetchPost,
  listComments,
  reportContent,
  listPostTags,
  updateComment,
  updatePost,
} from "../../api/community";
import { formatDateTime } from "../../shared/format";
import { SafeMarkdown } from "../../shared/markdown/SafeMarkdown";
import { errorMessage } from "../auth/formHelpers";
import { TagInput } from "../reports/TagInput";
import { BadgeList, POSTS_KEY, useRestrictedUntil } from "./CommunityPage";

const REASON_LABEL: Record<ReportReason, string> = {
  SPAM: "스팸",
  ABUSE: "욕설·괴롭힘",
  PERSONAL_INFO: "개인정보 노출",
  OTHER: "기타",
};

/** S12 글 상세: 안전 렌더링한 본문, 라벨, 댓글(답글 1단계), 수정·삭제·신고·작성자 차단. */
export function PostPage() {
  const { postId = "" } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const restrictedUntil = useRestrictedUntil();
  const post = useQuery({ queryKey: ["post", postId], queryFn: () => fetchPost(postId), retry: false });
  const [editing, setEditing] = useState(false);
  const [reporting, setReporting] = useState<{ targetType: "POST" | "COMMENT"; targetId: string } | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const remove = useMutation({
    mutationFn: () => deletePost(postId),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: POSTS_KEY });
      await navigate("/community");
    },
  });
  const block = useMutation({
    mutationFn: (publicProfileId: string) => blockUser(publicProfileId),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: POSTS_KEY });
      await queryClient.invalidateQueries({ queryKey: ["blocks"] });
      await navigate("/community");
    },
  });

  if (post.isPending) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (post.isError) {
    return (
      <main>
        <p className="form-error" role="alert">
          {errorMessage(post.error)}
        </p>
        <p>
          <Link to="/community">커뮤니티로</Link>
        </p>
      </main>
    );
  }
  const data = post.data;
  if (data.blockedAuthor) {
    return (
      <main>
        <p className="form-info" role="status">
          차단한 사용자의 글입니다. 내용을 표시하지 않습니다. 차단은 <Link to="/settings/profile">설정</Link>에서 풀 수 있습니다.
        </p>
        <p>
          <Link to="/community">커뮤니티로</Link>
        </p>
      </main>
    );
  }

  return (
    <main>
      <p className="muted">
        <Link to="/community">커뮤니티</Link>
        {data.instrument && ` / ${data.instrument.name} (${data.instrument.symbol})`}
      </p>
      {data.status === "HIDDEN" && (
        <p className="form-info" role="status">
          운영자가 숨긴 글입니다. 다른 사용자에게는 보이지 않습니다.
        </p>
      )}
      {editing ? (
        <PostEditForm post={data} onDone={() => setEditing(false)} />
      ) : (
        <article>
          <h1>{data.title}</h1>
          <p className="summary-line">
            <span>{data.author.nickname}</span>
            <BadgeList badges={data.badges} />
            <span>
              {formatDateTime(data.createdAt)}
              {data.editedAt && ` (수정됨 ${formatDateTime(data.editedAt)})`}
            </span>
          </p>
          {data.tags.length > 0 && (
            <p>
              {data.tags.map((tag) => (
                <Link key={tag} className="chip" to={`/community?tag=${encodeURIComponent(tag)}`}>
                  #{tag}
                </Link>
              ))}
            </p>
          )}
          {data.badges.length > 0 && (
            <p className="hint">라벨은 작성자가 직접 입력한 기록으로 계산한 것이며, 서비스가 보유를 확인한 것이 아닙니다.</p>
          )}
          <SafeMarkdown markdown={data.bodyMarkdown} />
          <p className="actions">
            {data.mine && data.status === "VISIBLE" && !restrictedUntil && (
              <button type="button" className="link" onClick={() => setEditing(true)}>
                수정
              </button>
            )}
            {data.mine && (
              <button
                type="button"
                className="link"
                disabled={remove.isPending}
                onClick={() => window.confirm("이 글을 삭제할까요? 되돌릴 수 없습니다.") && remove.mutate()}
              >
                삭제
              </button>
            )}
            {!data.mine && (
              <>
                <button type="button" className="link" onClick={() => setReporting({ targetType: "POST", targetId: data.postId })}>
                  신고
                </button>
                <button
                  type="button"
                  className="link"
                  disabled={block.isPending}
                  onClick={() =>
                    window.confirm(`${data.author.nickname} 님을 차단할까요? 이 사용자의 글이 목록에서 사라집니다.`) &&
                    block.mutate(data.author.publicProfileId)
                  }
                >
                  작성자 차단
                </button>
              </>
            )}
          </p>
        </article>
      )}
      {[remove, block].map(
        (mutation, index) =>
          mutation.isError && (
            <p key={index} className="form-error" role="alert">
              {errorMessage(mutation.error)}
            </p>
          ),
      )}
      {notice && (
        <p className="form-info" role="status">
          {notice}
        </p>
      )}
      {reporting && (
        <ReportForm
          target={reporting}
          onClose={(done) => {
            setReporting(null);
            setNotice(done ? "신고를 접수했습니다." : null);
          }}
        />
      )}
      <Comments post={data} restrictedUntil={restrictedUntil} onReport={(commentId) => setReporting({ targetType: "COMMENT", targetId: commentId })} />
    </main>
  );
}

function PostEditForm({ post, onDone }: { post: Post; onDone: () => void }) {
  const queryClient = useQueryClient();
  const [title, setTitle] = useState(post.title ?? "");
  const [tags, setTags] = useState(post.tags);
  const [body, setBody] = useState(post.bodyMarkdown ?? "");
  const save = useMutation({
    mutationFn: () => updatePost(post, { title, bodyMarkdown: body, tags }),
    onSuccess: async (updated) => {
      queryClient.setQueryData(["post", post.postId], updated);
      await queryClient.invalidateQueries({ queryKey: POSTS_KEY });
      onDone();
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };
  return (
    <form onSubmit={submit} aria-label="글 수정">
      <TagInput value={tags} onChange={setTags} scope="post-tags" load={listPostTags} />
      <label>
        제목 (1~120자)
        <input value={title} maxLength={120} onChange={(event) => setTitle(event.target.value)} required />
      </label>
      <label>
        본문 (Markdown)
        <textarea rows={12} value={body} onChange={(event) => setBody(event.target.value)} required />
      </label>
      <div className="actions">
        <button type="button" className="secondary" onClick={onDone}>
          취소
        </button>
        <button type="submit" disabled={save.isPending}>
          저장
        </button>
      </div>
      {save.isError && (
        <p className="form-error" role="alert">
          {errorMessage(save.error)}
        </p>
      )}
    </form>
  );
}

function ReportForm({
  target,
  onClose,
}: {
  target: { targetType: "POST" | "COMMENT"; targetId: string };
  onClose: (done: boolean) => void;
}) {
  const [reason, setReason] = useState<ReportReason>("SPAM");
  const [description, setDescription] = useState("");
  const send = useMutation({
    mutationFn: () => reportContent({ ...target, reasonCode: reason, description: description || undefined }),
    onSuccess: () => onClose(true),
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    send.mutate();
  };
  return (
    <form className="card" onSubmit={submit} role="dialog" aria-label="신고">
      <fieldset>
        <legend>사유</legend>
        {(Object.keys(REASON_LABEL) as ReportReason[]).map((value) => (
          <label key={value} className="inline">
            <input type="radio" name="reason" checked={reason === value} onChange={() => setReason(value)} /> {REASON_LABEL[value]}
          </label>
        ))}
      </fieldset>
      <label>
        설명 (선택)
        <textarea rows={3} maxLength={1000} value={description} onChange={(event) => setDescription(event.target.value)} />
      </label>
      <div className="actions">
        <button type="button" className="secondary" onClick={() => onClose(false)}>
          취소
        </button>
        <button type="submit" disabled={send.isPending}>
          신고
        </button>
      </div>
      {send.isError && (
        <p className="form-error" role="alert">
          {errorMessage(send.error)}
        </p>
      )}
    </form>
  );
}

function Comments({
  post,
  restrictedUntil,
  onReport,
}: {
  post: Post;
  restrictedUntil: string | null;
  onReport: (commentId: string) => void;
}) {
  const queryClient = useQueryClient();
  const key = ["comments", post.postId] as const;
  const comments = useQuery({ queryKey: key, queryFn: () => listComments(post.postId), retry: false });
  const [replyTo, setReplyTo] = useState<string | null>(null);
  const [editing, setEditing] = useState<string | null>(null);
  const refresh = async () => {
    setReplyTo(null);
    setEditing(null);
    await queryClient.invalidateQueries({ queryKey: key });
    await queryClient.invalidateQueries({ queryKey: ["post", post.postId] });
  };
  const remove = useMutation({ mutationFn: deleteComment, onSuccess: refresh });
  const canWrite = post.status === "VISIBLE" && !restrictedUntil;
  const all = comments.data?.items ?? [];
  const top = all.filter((comment) => comment.parentCommentId === null);
  const repliesOf = (commentId: string) => all.filter((comment) => comment.parentCommentId === commentId);

  const render = (comment: Comment, reply: boolean) => (
    <li key={comment.commentId} className={reply ? "comment reply" : "comment"}>
      {comment.bodyMarkdown === null ? (
        <p className="muted">
          {comment.blockedAuthor
            ? "차단한 사용자의 댓글입니다."
            : comment.status === "DELETED"
              ? "삭제된 댓글입니다."
              : "운영자가 숨긴 댓글입니다."}
        </p>
      ) : editing === comment.commentId ? (
        <CommentForm
          label="댓글 수정"
          initial={comment.bodyMarkdown}
          submitLabel="저장"
          onCancel={() => setEditing(null)}
          onSubmit={(body) => updateComment(comment, body)}
          onDone={refresh}
        />
      ) : (
        <>
          <p className="summary-line">
            <strong>{comment.author?.nickname}</strong>
            <BadgeList badges={comment.badges} />
            <span className="muted">
              {formatDateTime(comment.createdAt)}
              {comment.editedAt && " (수정됨)"}
            </span>
          </p>
          <SafeMarkdown markdown={comment.bodyMarkdown} />
          <p className="actions">
            {!reply && canWrite && (
              <button type="button" className="link" onClick={() => setReplyTo(comment.commentId)}>
                답글
              </button>
            )}
            {comment.mine && !restrictedUntil && comment.status === "VISIBLE" && (
              <button type="button" className="link" onClick={() => setEditing(comment.commentId)}>
                수정
              </button>
            )}
            {comment.mine && (
              <button type="button" className="link" disabled={remove.isPending} onClick={() => remove.mutate(comment.commentId)}>
                삭제
              </button>
            )}
            {!comment.mine && (
              <button type="button" className="link" onClick={() => onReport(comment.commentId)}>
                신고
              </button>
            )}
          </p>
        </>
      )}
      {!reply && (
        <ul className="comments">
          {repliesOf(comment.commentId).map((child) => render(child, true))}
          {replyTo === comment.commentId && (
            <li className="comment reply">
              <CommentForm
                label="답글 쓰기"
                initial=""
                submitLabel="답글 등록"
                onCancel={() => setReplyTo(null)}
                onSubmit={(body) => createComment(post.postId, body, comment.commentId)}
                onDone={refresh}
              />
            </li>
          )}
        </ul>
      )}
    </li>
  );

  return (
    <section aria-label="댓글">
      <h2>댓글 {post.commentCount}</h2>
      {comments.isPending && <p role="status">불러오는 중…</p>}
      {comments.isError && (
        <p className="form-error" role="alert">
          {errorMessage(comments.error)}{" "}
          <button type="button" className="link" onClick={() => void comments.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {remove.isError && (
        <p className="form-error" role="alert">
          {errorMessage(remove.error)}
        </p>
      )}
      {comments.data && top.length === 0 && <p className="empty">아직 댓글이 없습니다.</p>}
      <ul className="comments">{top.map((comment) => render(comment, false))}</ul>
      {canWrite ? (
        <CommentForm
          label="댓글 쓰기"
          initial=""
          submitLabel="댓글 등록"
          onSubmit={(body) => createComment(post.postId, body)}
          onDone={refresh}
        />
      ) : (
        restrictedUntil && (
          <p className="form-info" role="status">
            {formatDateTime(restrictedUntil)}까지 작성이 제한됩니다.
          </p>
        )
      )}
    </section>
  );
}

function CommentForm({
  label,
  initial,
  submitLabel,
  onSubmit,
  onDone,
  onCancel,
}: {
  label: string;
  initial: string;
  submitLabel: string;
  onSubmit: (body: string) => Promise<unknown>;
  onDone: () => unknown;
  onCancel?: () => void;
}) {
  const [body, setBody] = useState(initial);
  const send = useMutation({
    mutationFn: () => onSubmit(body),
    onSuccess: async () => {
      setBody("");
      await onDone();
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    send.mutate();
  };
  return (
    <form onSubmit={submit} aria-label={label}>
      <label>
        {label} (2,000자까지)
        <textarea rows={3} maxLength={2000} value={body} onChange={(event) => setBody(event.target.value)} required />
      </label>
      <div className="actions">
        {onCancel && (
          <button type="button" className="secondary" onClick={onCancel}>
            취소
          </button>
        )}
        <button type="submit" disabled={send.isPending || body.trim() === ""}>
          {submitLabel}
        </button>
      </div>
      {send.isError && (
        <p className="form-error" role="alert">
          {errorMessage(send.error)}
        </p>
      )}
    </form>
  );
}
