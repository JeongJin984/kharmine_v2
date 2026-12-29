import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { type ReportItem, updateReport } from "../../api/reports";
import { Modal } from "../../shared/Modal";
import { errorMessage } from "../auth/formHelpers";
import { REPORTS_KEY, SHARED_REPORTS_KEY } from "./keys";

/** 공개 상태 문구. 운영자가 숨겼으면 공개 여부보다 그것을 먼저 알린다. */
export function visibilityLabel(report: ReportItem): string {
  if (report.hiddenByOperator) {
    return "운영자가 숨김";
  }
  return report.visibility === "PUBLIC" ? "공개" : "비공개";
}

/** 리포트 하나를 공개하거나 비공개로 돌리는 버튼. 공개는 무엇이 보이는지 알리고 한 번 더 묻는다. */
export function ShareButton({ report, className = "link" }: { report: ReportItem; className?: string }) {
  const queryClient = useQueryClient();
  const [asking, setAsking] = useState(false);
  const change = useMutation({
    mutationFn: (visibility: "PUBLIC" | "PRIVATE") => updateReport(report, { visibility }),
    onSuccess: async () => {
      setAsking(false);
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: REPORTS_KEY }),
        queryClient.invalidateQueries({ queryKey: SHARED_REPORTS_KEY }),
        queryClient.invalidateQueries({ queryKey: ["report", report.reportId] }),
      ]);
    },
  });
  const error = change.isError && (
    <p className="form-error" role="alert">
      {errorMessage(change.error)}
    </p>
  );
  if (report.visibility === "PUBLIC") {
    return (
      <>
        <button type="button" className={className} disabled={change.isPending} onClick={() => change.mutate("PRIVATE")}>
          비공개로
        </button>
        {error}
      </>
    );
  }
  // 발행본이 있고 운영자가 숨기지 않은 활성 리포트만 공개할 수 있다(서버도 막는다).
  if (report.hiddenByOperator || report.latestRevisionNumber === null || report.status !== "ACTIVE") {
    return null;
  }
  return (
    <>
      <button type="button" className={className} onClick={() => setAsking(true)}>
        공개
      </button>
      {asking && (
        <Modal title="리포트를 공개할까요?" onClose={() => setAsking(false)}>
          <p>
            &ldquo;{report.title}&rdquo;를 로그인한 모든 회원이 리포트 페이지에서 찾아 읽을 수 있게 됩니다. 앞으로 발행하는 새 리비전도 바로 보입니다.
          </p>
          <ul>
            <li>
              보이는 것: 닉네임, 제목·요약·본문, 태그, 관련 종목, 포트폴리오 이름(<strong>{report.portfolioName}</strong>)
            </li>
            <li>보이지 않는 것: 계좌, 보유 수량·금액, 목표 비중과 투자 논리, 초안, 이전 리비전</li>
          </ul>
          <p className="muted">본문에 직접 적은 금액이나 수량은 그대로 보입니다. 언제든 비공개로 돌릴 수 있습니다.</p>
          {error}
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setAsking(false)}>
              취소
            </button>
            <button type="button" disabled={change.isPending} onClick={() => change.mutate("PUBLIC")}>
              공개하기
            </button>
          </div>
        </Modal>
      )}
    </>
  );
}
