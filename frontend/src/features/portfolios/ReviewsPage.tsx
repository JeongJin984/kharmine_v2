import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { useParams } from "react-router";
import { type PortfolioDetail, type ReviewDecision, addReview, listReviews } from "../../api/portfolios";
import { formatDate, formatDateTime } from "../../shared/format";
import { SafeMarkdown } from "../../shared/markdown/SafeMarkdown";
import { errorMessage } from "../auth/formHelpers";
import { PortfolioShell } from "./PortfolioShell";

const DECISION_LABEL: Record<ReviewDecision, string> = {
  KEEP: "유지 (KEEP)",
  REVISE: "수정 (REVISE)",
  ABANDON: "폐기 (ABANDON)",
};

/** S10 점검 기록: 작성 후 고칠 수 없다. 정정은 이전 기록을 가리키는 새 기록으로 남긴다. */
export function ReviewsPage() {
  const { portfolioId = "" } = useParams();
  return <PortfolioShell portfolioId={portfolioId}>{(detail) => <Reviews portfolioId={portfolioId} detail={detail} />}</PortfolioShell>;
}

function Reviews({ portfolioId, detail }: { portfolioId: string; detail: PortfolioDetail }) {
  const queryClient = useQueryClient();
  const reviews = useQuery({ queryKey: ["reviews", portfolioId], queryFn: () => listReviews(portfolioId) });
  const [decision, setDecision] = useState<ReviewDecision>("KEEP");
  const [supporting, setSupporting] = useState("");
  const [opposing, setOpposing] = useState("");
  const [nextCheck, setNextCheck] = useState("");
  const [correctionOf, setCorrectionOf] = useState("");
  const [opened, setOpened] = useState<string | null>(null);

  const add = useMutation({
    mutationFn: () =>
      addReview(portfolioId, {
        decision,
        supportingEvidenceMarkdown: supporting || undefined,
        opposingEvidenceMarkdown: opposing || undefined,
        // 날짜만 고르면 그날 0시(UTC)로 보낸다.
        nextCheckAt: nextCheck ? `${nextCheck}T00:00:00Z` : null,
        correctionOfReviewId: correctionOf || null,
      }),
    onSuccess: async () => {
      setSupporting("");
      setOpposing("");
      setNextCheck("");
      setCorrectionOf("");
      await queryClient.invalidateQueries({ queryKey: ["reviews", portfolioId] });
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    add.mutate();
  };
  const canWrite = detail.portfolio.status !== "ARCHIVED" && detail.portfolio.currentPlan !== null;

  return (
    <>
      <section aria-label="점검 기록">
        <h2>점검 기록</h2>
        {reviews.isPending && <p role="status">불러오는 중…</p>}
        {reviews.isError && (
          <p className="form-error" role="alert">
            {errorMessage(reviews.error)}{" "}
            <button type="button" className="link" onClick={() => void reviews.refetch()}>
              다시 시도
            </button>
          </p>
        )}
        {reviews.data && reviews.data.length === 0 && <p className="empty">아직 점검 기록이 없습니다.</p>}
        {reviews.data && reviews.data.length > 0 && (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">점검일</th>
                  <th scope="col">계획</th>
                  <th scope="col">결정</th>
                  <th scope="col">다음 점검</th>
                  <th scope="col">
                    <span className="visually-hidden">동작</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {reviews.data.map((review) => (
                  <tr key={review.reviewId}>
                    <td>{formatDateTime(review.reviewedAt)}</td>
                    <td>v{review.planVersionNumber}</td>
                    <td>
                      {DECISION_LABEL[review.decision]}
                      {review.correctionOfReviewId && <span className="muted"> · 정정 기록</span>}
                    </td>
                    <td>{formatDate(review.nextCheckAt)}</td>
                    <td>
                      <button
                        type="button"
                        className="link"
                        aria-expanded={opened === review.reviewId}
                        onClick={() => setOpened(opened === review.reviewId ? null : review.reviewId)}
                      >
                        {opened === review.reviewId ? "접기" : "보기"}
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {reviews.data
          ?.filter((review) => review.reviewId === opened)
          .map((review) => (
            <div key={review.reviewId} className="card">
              <h3>지지 근거</h3>
              {review.supportingEvidenceMarkdown ? <SafeMarkdown markdown={review.supportingEvidenceMarkdown} /> : <p className="muted">없음</p>}
              <h3>반대 근거</h3>
              {review.opposingEvidenceMarkdown ? <SafeMarkdown markdown={review.opposingEvidenceMarkdown} /> : <p className="muted">없음</p>}
            </div>
          ))}
      </section>

      {canWrite ? (
        <form className="card" onSubmit={submit} aria-label="점검 기록 쓰기">
          <h2>기록 쓰기</h2>
          <p className="hint">
            기록은 저장한 뒤 고칠 수 없습니다. 틀린 곳은 정정 기록으로 남깁니다. 폐기(ABANDON)를 골라도 매도나 보관은 일어나지
            않습니다. 기록만 남습니다.
          </p>
          <fieldset>
            <legend>결정</legend>
            {(Object.keys(DECISION_LABEL) as ReviewDecision[]).map((value) => (
              <label key={value} className="inline">
                <input type="radio" name="decision" checked={decision === value} onChange={() => setDecision(value)} />{" "}
                {DECISION_LABEL[value]}
              </label>
            ))}
          </fieldset>
          <label>
            지지 근거 (Markdown)
            <textarea rows={4} value={supporting} onChange={(event) => setSupporting(event.target.value)} />
          </label>
          <label>
            반대 근거 (Markdown)
            <textarea rows={4} value={opposing} onChange={(event) => setOpposing(event.target.value)} />
          </label>
          <div className="form-grid">
            <label>
              다음 점검일 (선택)
              <input type="date" value={nextCheck} onChange={(event) => setNextCheck(event.target.value)} />
            </label>
            <label>
              정정할 기록 (선택)
              <select value={correctionOf} onChange={(event) => setCorrectionOf(event.target.value)}>
                <option value="">새 기록</option>
                {(reviews.data ?? []).map((review) => (
                  <option key={review.reviewId} value={review.reviewId}>
                    {formatDateTime(review.reviewedAt)} · {DECISION_LABEL[review.decision]}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <div className="actions">
            <button type="submit" disabled={add.isPending}>
              기록 저장 (수정 불가)
            </button>
          </div>
          {add.isError && (
            <p className="form-error" role="alert">
              {errorMessage(add.error)}
            </p>
          )}
        </form>
      ) : (
        <p className="empty">
          {detail.portfolio.status === "ARCHIVED" ? "보관된 포트폴리오에는 기록을 남길 수 없습니다." : "계획을 발행한 뒤에 점검 기록을 남길 수 있습니다."}
        </p>
      )}
    </>
  );
}
