import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useNavigate } from "react-router";
import { resetPassword } from "../../api/auth";
import { PASSWORD_MAX, PASSWORD_MIN, errorMessage } from "./formHelpers";
import { ME_QUERY_KEY } from "./useMe";
import { useTokenFromAddress } from "./useTokenFromAddress";

/**
 * S01 비밀번호 설정. 관리자가 준 일회용 링크(`#token=…`, 24시간)로 들어와 비밀번호를 정한다.
 * 새 계정의 첫 비밀번호와 잊어버린 비밀번호를 같은 화면에서 다룬다. 링크 없이 열면 안내만 보여 준다.
 */
export function PasswordResetPage() {
  const token = useTokenFromAddress();

  // key: 다른 링크를 다시 열면 입력 상태를 새로 시작한다.
  return token === null ? <NoLinkNotice /> : <SetPasswordForm key={token} token={token} />;
}

function NoLinkNotice() {
  return (
    <main className="auth">
      <h1>비밀번호 설정</h1>
      <p role="status">
        이 화면은 관리자가 준 비밀번호 설정 링크로 열어야 합니다. 링크가 없거나 만료됐다면 관리자에게 새 링크를
        요청하세요.
      </p>
      <p className="auth-links">
        <Link to="/login">로그인으로</Link>
      </p>
    </main>
  );
}

function SetPasswordForm({ token }: { token: string }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [password, setPassword] = useState("");
  const [passwordAgain, setPasswordAgain] = useState("");
  const [localError, setLocalError] = useState<string | null>(null);
  const mutation = useMutation({
    mutationFn: () => resetPassword(token, password),
    onSuccess: async () => {
      // 비밀번호를 정하면 그 계정의 세션이 모두 끊긴다. 이 브라우저의 로그인 상태도 다시 확인한다.
      await queryClient.invalidateQueries({ queryKey: ME_QUERY_KEY });
      await navigate("/login?password-set", { replace: true });
    },
  });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    const length = Array.from(password).length;
    if (length < PASSWORD_MIN || length > PASSWORD_MAX) {
      setLocalError(`비밀번호는 ${PASSWORD_MIN}~${PASSWORD_MAX}자로 입력해 주세요.`);
      return;
    }
    if (password !== passwordAgain) {
      setLocalError("비밀번호 확인이 일치하지 않습니다.");
      return;
    }
    setLocalError(null);
    mutation.mutate();
  }

  const shownError = localError ?? (mutation.isError ? errorMessage(mutation.error) : null);

  return (
    <main className="auth">
      <h1>비밀번호 설정</h1>
      <form onSubmit={onSubmit} noValidate>
        <label htmlFor="reset-password">새 비밀번호</label>
        <input
          id="reset-password"
          type="password"
          autoComplete="new-password"
          required
          aria-describedby="reset-password-hint"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
        <p id="reset-password-hint" className="hint">
          {PASSWORD_MIN}~{PASSWORD_MAX}자. 설정하면 모든 기기에서 로그아웃됩니다.
        </p>
        <label htmlFor="reset-password-again">새 비밀번호 확인</label>
        <input
          id="reset-password-again"
          type="password"
          autoComplete="new-password"
          required
          value={passwordAgain}
          onChange={(event) => setPasswordAgain(event.target.value)}
        />
        {shownError && (
          <p className="form-error" role="alert">
            {shownError}
          </p>
        )}
        <button type="submit" disabled={mutation.isPending}>
          {mutation.isPending ? "설정 중…" : "비밀번호 설정하기"}
        </button>
      </form>
      <p className="auth-links">
        <Link to="/login">로그인으로</Link>
      </p>
    </main>
  );
}
