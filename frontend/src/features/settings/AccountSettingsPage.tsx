import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useNavigate } from "react-router";
import { reauthenticate, requestWithdrawal } from "../../api/auth";
import { listBlocks } from "../../api/community";
import { listTags } from "../../api/reports";
import { errorMessage } from "../auth/formHelpers";
import { SettingsTabs } from "./SettingsTabs";

/** S13 설정 › 계정: 차단·태그 관리로 가는 길과 탈퇴(AUTH-07). */
export function AccountSettingsPage() {
  const blocks = useQuery({ queryKey: ["blocks"], queryFn: listBlocks });
  const tags = useQuery({ queryKey: ["report-tags", "all"], queryFn: () => listTags() });
  return (
    <main>
      <h1>계정</h1>
      <SettingsTabs />
      <ul>
        <li>
          차단한 사용자 {blocks.data ? `${blocks.data.length}명` : "–"} · <Link to="/settings/profile">관리</Link>
        </li>
        <li>
          리포트 태그 {tags.data ? `${tags.data.length}개` : "–"} · <Link to="/settings/tags">관리</Link>
        </li>
      </ul>
      <Withdrawal />
    </main>
  );
}

function Withdrawal() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [password, setPassword] = useState("");
  const [understood, setUnderstood] = useState(false);
  const withdraw = useMutation({
    mutationFn: async () => {
      await reauthenticate(password);
      await requestWithdrawal();
    },
    onSuccess: async () => {
      // 다른 사용자가 같은 브라우저를 쓸 때 이전 데이터가 남지 않게 먼저 비운다.
      queryClient.clear();
      await navigate("/login?withdrawn=1", { replace: true });
    },
  });
  function onSubmit(event: FormEvent) {
    event.preventDefault();
    withdraw.mutate();
  }
  return (
    <section aria-labelledby="withdrawal-heading">
      <h2 id="withdrawal-heading">탈퇴</h2>
      <p>탈퇴를 요청하면 라벨 공개가 바로 멈추고 삭제 작업이 시작됩니다. 모든 기기에서 로그아웃되고, 되돌릴 수 없습니다.</p>
      <ul>
        <li>지워지는 것: 이메일, 계좌와 거래, 포트폴리오의 배정·목표·투자 논리, 추가 리포트, 라벨 설정.</li>
        <li>남는 것: 커뮤니티에 쓴 글과 댓글, 닉네임. 원하지 않으면 탈퇴하기 전에 글을 지우세요.</li>
      </ul>
      <form onSubmit={onSubmit} noValidate className="narrow" aria-label="탈퇴">
        <label className="inline">
          <input type="checkbox" checked={understood} onChange={(event) => setUnderstood(event.target.checked)} /> 되돌릴 수 없음을
          이해했습니다
        </label>
        <label htmlFor="withdrawal-password">비밀번호 재확인</label>
        <input
          id="withdrawal-password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
        {withdraw.isError && (
          <p className="form-error" role="alert">
            {errorMessage(withdraw.error)}
          </p>
        )}
        <button type="submit" disabled={withdraw.isPending || !understood || password === ""}>
          {withdraw.isPending ? "접수 중…" : "탈퇴 요청"}
        </button>
      </form>
    </section>
  );
}
