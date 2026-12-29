import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { type PlanTarget, fetchThesisReport } from "../../api/portfolios";
import { formatDateTime, formatPct } from "../../shared/format";
import { ReportLayout } from "../../shared/markdown/ReportLayout";
import { SafeMarkdown } from "../../shared/markdown/SafeMarkdown";
import { errorCode, errorMessage } from "../auth/formHelpers";

/** 목표 비중 표: 항목 | 목표 % | 허용 범위. 그 버전에 저장된 값만 보여 준다(시세·평가 없음). */
export function TargetTable({ targets, previous }: { targets: PlanTarget[]; previous?: PlanTarget[] }) {
  const before = new Map((previous ?? []).map((target) => [target.key, target]));
  const removed = (previous ?? []).filter((target) => !targets.some((current) => current.key === target.key));
  return (
    <div className="table-scroll">
      <table>
        <caption>목표 비중</caption>
        <thead>
          <tr>
            <th scope="col">항목</th>
            {previous && (
              <th scope="col" className="num">
                이전 목표 %
              </th>
            )}
            <th scope="col" className="num">
              목표 %
            </th>
            <th scope="col" className="num">
              허용 범위
            </th>
          </tr>
        </thead>
        <tbody>
          {targets.map((target) => (
            <tr key={target.key}>
              <th scope="row">{target.label}</th>
              {previous && <td className="num">{formatPct(before.get(target.key)?.targetWeightPct ?? null)}</td>}
              <td className="num">{formatPct(target.targetWeightPct)}</td>
              <td className="num">{target.tolerancePp === null ? "기본값" : `±${formatPct(target.tolerancePp)}%p`}</td>
            </tr>
          ))}
          {removed.map((target) => (
            <tr key={target.key}>
              <th scope="row">{target.label}</th>
              <td className="num">{formatPct(target.targetWeightPct)}</td>
              <td className="num">없음</td>
              <td className="num">–</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/**
 * S15 투자 논리 리포트 뷰어. 읽기 전용이고 시세를 받지 않는다(발행 시점 문서).
 * 발행된 버전은 고칠 수 없어 편집 버튼 대신 "이 버전으로 새 초안 만들기"만 둔다.
 */
export function ThesisViewerPage() {
  const { portfolioId = "", versionNumber = "" } = useParams();
  const version = Number(versionNumber);
  const [comparing, setComparing] = useState(false);
  const report = useQuery({
    queryKey: ["thesis", portfolioId, version],
    queryFn: () => fetchThesisReport(portfolioId, version),
    enabled: Number.isInteger(version) && version > 0,
    // 발행본은 바뀌지 않는다.
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  });
  const previousVersion = report.data?.previousVersionNumber ?? null;
  const previous = useQuery({
    queryKey: ["thesis", portfolioId, previousVersion],
    queryFn: () => fetchThesisReport(portfolioId, previousVersion ?? 0),
    enabled: comparing && previousVersion !== null,
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  });

  if (report.isPending) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (report.isError) {
    const storage = errorCode(report.error) === "REPORT_STORAGE_UNAVAILABLE";
    return (
      <main>
        <p className="form-error" role="alert">
          {storage ? "리포트 저장소에 연결하지 못해 본문을 불러올 수 없습니다. 다른 기능은 계속 쓸 수 있습니다." : errorMessage(report.error)}{" "}
          <button type="button" className="link" onClick={() => void report.refetch()}>
            다시 시도
          </button>
        </p>
        <p>
          <Link to={`/portfolios/${portfolioId}`}>포트폴리오로 돌아가기</Link>
        </p>
      </main>
    );
  }
  const data = report.data;
  const base = `/portfolios/${portfolioId}`;
  return (
    <main className="report-page">
      <nav className="toolbar bar no-print" aria-label="리포트 이동">
        <Link to={base}>현재 평가 보기</Link>
        {data.previousVersionNumber !== null ? (
          <Link to={`${base}/plans/${data.previousVersionNumber}/report`}>‹ 이전 버전 v{data.previousVersionNumber}</Link>
        ) : (
          <span className="muted">첫 버전</span>
        )}
        {data.nextVersionNumber !== null ? (
          <Link to={`${base}/plans/${data.nextVersionNumber}/report`}>다음 버전 v{data.nextVersionNumber} ›</Link>
        ) : (
          <span className="muted">최신 버전</span>
        )}
        {data.previousVersionNumber !== null && (
          <label className="inline">
            <input type="checkbox" checked={comparing} onChange={(event) => setComparing(event.target.checked)} /> 바로 이전
            버전과 비교
          </label>
        )}
        <button type="button" className="secondary" onClick={() => window.print()}>
          인쇄
        </button>
        <Link to={`${base}/plan?restore=${data.versionNumber}`}>이 버전으로 새 초안 만들기</Link>
      </nav>
      <ReportLayout
        title={data.title}
        summary={data.summary}
        facts={[
          ["포트폴리오", data.portfolioName],
          ["계획 버전", `v${data.versionNumber}`],
          ["발행", formatDateTime(data.effectiveFrom)],
          ["변경 사유", data.changeReason],
          ["예상 읽기 시간", `약 ${data.readingMinutes}분`],
        ]}
        outline={data.outline}
        markdown={data.thesisMarkdown}
        beforeBody={<TargetTable targets={data.targets} previous={comparing ? previous.data?.targets : undefined} />}
        afterBody={
          comparing && (
            <section className="no-print" aria-label="이전 버전 본문">
              <h2>이전 버전 v{data.previousVersionNumber} 본문</h2>
              {previous.isPending && <p role="status">불러오는 중…</p>}
              {previous.isError && (
                <p className="form-error" role="alert">
                  {errorMessage(previous.error)}
                </p>
              )}
              {previous.data && (
                <>
                  <p className="muted">
                    {previous.data.title} · {formatDateTime(previous.data.effectiveFrom)} 발행
                  </p>
                  {/* 같은 화면에 제목 id가 두 번 생기지 않도록 이전 본문은 목차 없이 그대로 보여 준다. */}
                  <div className="card compare-body">
                    <SafeMarkdown markdown={previous.data.thesisMarkdown.replace(/^( {0,3})#{1,6}\s+/gm, "$1**▸** ")} />
                  </div>
                </>
              )}
            </section>
          )
        }
      />
      <p className="muted no-print">이 리포트는 발행 시점의 문서입니다. 시세·평가액·현재 비중은 포트폴리오 상세에서 봅니다.</p>
    </main>
  );
}
