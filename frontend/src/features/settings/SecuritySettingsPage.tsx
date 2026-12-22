import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { changePassword, listSessions, terminateOtherSessions, terminateSession } from "../../api/auth";
import { PASSWORD_MAX, PASSWORD_MIN, errorMessage } from "../auth/formHelpers";
import { SettingsTabs } from "./SettingsTabs";

const SESSIONS_QUERY_KEY = ["me", "sessions"] as const;

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString("ko-KR", { dateStyle: "medium", timeStyle: "short" });
}

/** S13 설정 › 보안: 비밀번호 변경과 내 세션(AUTH-05). */
export function SecuritySettingsPage() {
  return (
    <main>
      <h1>보안</h1>
      <SettingsTabs />
      <PasswordSection />
      <SessionsSection />
    </main>
  );
}

function PasswordSection() {
  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [newPasswordAgain, setNewPasswordAgain] = useState("");
  const [localError, setLocalError] = useState<string | null>(null);

  const mutation = useMutation({
    mutationFn: () => changePassword(currentPassword, newPassword),
    onSuccess: () => {
      setCurrentPassword("");
      setNewPassword("");
      setNewPasswordAgain("");
    },
  });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    const length = Array.from(newPassword).length;
    if (length < PASSWORD_MIN || length > PASSWORD_MAX) {
      setLocalError(`새 비밀번호는 ${PASSWORD_MIN}~${PASSWORD_MAX}자로 입력해 주세요.`);
      return;
    }
    if (newPassword !== newPasswordAgain) {
      setLocalError("새 비밀번호 확인이 일치하지 않습니다.");
      return;
    }
    setLocalError(null);
    mutation.mutate();
  }

  const shownError = localError ?? (mutation.isError ? errorMessage(mutation.error) : null);

  return (
    <section aria-labelledby="password-heading">
      <h2 id="password-heading">비밀번호 변경</h2>
      <form onSubmit={onSubmit} noValidate className="narrow">
        <label htmlFor="current-password">현재 비밀번호</label>
        <input
          id="current-password"
          type="password"
          autoComplete="current-password"
          required
          value={currentPassword}
          onChange={(event) => setCurrentPassword(event.target.value)}
        />
        <label htmlFor="new-password">새 비밀번호</label>
        <input
          id="new-password"
          type="password"
          autoComplete="new-password"
          required
          value={newPassword}
          onChange={(event) => setNewPassword(event.target.value)}
        />
        <label htmlFor="new-password-again">새 비밀번호 확인</label>
        <input
          id="new-password-again"
          type="password"
          autoComplete="new-password"
          required
          value={newPasswordAgain}
          onChange={(event) => setNewPasswordAgain(event.target.value)}
        />
        {shownError && (
          <p className="form-error" role="alert">
            {shownError}
          </p>
        )}
        {mutation.isSuccess && !shownError && (
          <p className="form-info" role="status">
            비밀번호를 바꿨습니다.
          </p>
        )}
        <button type="submit" disabled={mutation.isPending || currentPassword === ""}>
          {mutation.isPending ? "변경 중…" : "비밀번호 변경"}
        </button>
      </form>
    </section>
  );
}

function SessionsSection() {
  const queryClient = useQueryClient();
  const sessions = useQuery({ queryKey: SESSIONS_QUERY_KEY, queryFn: listSessions });
  const refresh = () => queryClient.invalidateQueries({ queryKey: SESSIONS_QUERY_KEY });
  const endOne = useMutation({ mutationFn: terminateSession, onSuccess: refresh });
  const endOthers = useMutation({ mutationFn: terminateOtherSessions, onSuccess: refresh });
  const actionError = endOne.isError ? endOne.error : endOthers.isError ? endOthers.error : null;

  return (
    <section aria-labelledby="sessions-heading">
      <h2 id="sessions-heading">로그인된 기기</h2>
      {sessions.isPending && <p role="status">불러오는 중…</p>}
      {sessions.isError && (
        <p className="form-error" role="alert">
          {errorMessage(sessions.error)}{" "}
          <button type="button" className="link" onClick={() => void sessions.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {actionError !== null && (
        <p className="form-error" role="alert">
          {errorMessage(actionError)}
        </p>
      )}
      {sessions.data && (
        <>
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">기기</th>
                  <th scope="col">접속 위치(IP)</th>
                  <th scope="col">로그인</th>
                  <th scope="col">마지막 활동</th>
                  <th scope="col">
                    <span className="visually-hidden">동작</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {sessions.data.map((session) => (
                  <tr key={session.sessionManagementId}>
                    <td>
                      {session.userAgentSummary ?? "알 수 없음"}
                      {session.current && " (이 기기)"}
                    </td>
                    <td>{session.maskedIp ?? "–"}</td>
                    <td>{formatTime(session.authenticatedAt)}</td>
                    <td>{formatTime(session.lastSeenAt)}</td>
                    <td>
                      {!session.current && (
                        <button
                          type="button"
                          className="secondary"
                          disabled={endOne.isPending}
                          onClick={() => endOne.mutate(session.sessionManagementId)}
                        >
                          로그아웃시키기
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {sessions.data.some((session) => !session.current) && (
            <button
              type="button"
              className="secondary"
              disabled={endOthers.isPending}
              onClick={() => endOthers.mutate()}
            >
              다른 기기 모두 로그아웃
            </button>
          )}
        </>
      )}
    </section>
  );
}
