import { useQuery } from "@tanstack/react-query";
import { Link, useParams } from "react-router";
import { type PortfolioDetail, listPlans, listSnapshots } from "../../api/portfolios";
import { CALCULATION_LABEL, FRESHNESS_LABEL, formatDateTime, formatKrw } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { PortfolioShell } from "./PortfolioShell";

/** S10 이력: 계획 버전 목록(누르면 리포트 뷰어)과 평가 이력. */
export function HistoryPage() {
  const { portfolioId = "" } = useParams();
  return <PortfolioShell portfolioId={portfolioId}>{(detail) => <History portfolioId={portfolioId} detail={detail} />}</PortfolioShell>;
}

function History({ portfolioId, detail }: { portfolioId: string; detail: PortfolioDetail }) {
  const plans = useQuery({ queryKey: ["plans", portfolioId], queryFn: () => listPlans(portfolioId) });
  const snapshots = useQuery({ queryKey: ["snapshots", portfolioId], queryFn: () => listSnapshots(portfolioId) });
  const readOnly = detail.portfolio.status === "ARCHIVED";
  return (
    <>
      <section aria-label="계획 버전">
        <h2>계획 버전</h2>
        {plans.isPending && <p role="status">불러오는 중…</p>}
        {plans.isError && (
          <p className="form-error" role="alert">
            {errorMessage(plans.error)}{" "}
            <button type="button" className="link" onClick={() => void plans.refetch()}>
              다시 시도
            </button>
          </p>
        )}
        {plans.data && plans.data.length === 0 && <p className="empty">아직 발행한 계획이 없습니다.</p>}
        {plans.data && plans.data.length > 0 && (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">버전</th>
                  <th scope="col">리포트 제목</th>
                  <th scope="col">발행 시각</th>
                  <th scope="col">사유</th>
                  <th scope="col">
                    <span className="visually-hidden">동작</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {plans.data.map((plan) => (
                  <tr key={plan.versionNumber}>
                    <td>v{plan.versionNumber}</td>
                    <td>
                      <Link to={`/portfolios/${portfolioId}/plans/${plan.versionNumber}/report`}>{plan.title}</Link>
                      {plan.summary && <div className="muted">{plan.summary}</div>}
                    </td>
                    <td>{formatDateTime(plan.effectiveFrom)}</td>
                    <td>{plan.changeReason}</td>
                    <td>
                      {!readOnly && <Link to={`/portfolios/${portfolioId}/plan?restore=${plan.versionNumber}`}>초안으로 복원</Link>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <section aria-label="평가 이력">
        <h2>평가 이력</h2>
        {snapshots.isPending && <p role="status">불러오는 중…</p>}
        {snapshots.isError && (
          <p className="form-error" role="alert">
            {errorMessage(snapshots.error)}{" "}
            <button type="button" className="link" onClick={() => void snapshots.refetch()}>
              다시 시도
            </button>
          </p>
        )}
        {snapshots.data && snapshots.data.length === 0 && <p className="empty">아직 저장된 평가가 없습니다.</p>}
        {snapshots.data && snapshots.data.length > 0 && (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">평가 시각</th>
                  <th scope="col">계획</th>
                  <th scope="col" className="num">
                    총액
                  </th>
                  <th scope="col">상태</th>
                </tr>
              </thead>
              <tbody>
                {snapshots.data.map((snapshot) => (
                  <tr key={snapshot.snapshotId}>
                    <td>{formatDateTime(snapshot.valuationAt)}</td>
                    <td>{snapshot.planVersionNumber === null ? "–" : `v${snapshot.planVersionNumber}`}</td>
                    <td className="num">{formatKrw(snapshot.totalValueKrw)}</td>
                    <td>
                      {snapshot.redactionReason === "ACCOUNT_DELETED"
                        ? "삭제된 계좌 포함 (금액을 비웠습니다)"
                        : snapshot.redactionReason === "USER_WITHDRAWN"
                          ? "금액을 비웠습니다"
                          : `${CALCULATION_LABEL[snapshot.calculationStatus]} · 시세 ${FRESHNESS_LABEL[snapshot.freshness]}`}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        <p className="muted">지난 평가는 그때의 계획·가격으로 계산한 기록입니다. 새 계획을 발행해도 바뀌지 않습니다.</p>
      </section>
    </>
  );
}
