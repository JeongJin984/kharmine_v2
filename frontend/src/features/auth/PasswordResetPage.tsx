import { useMutation } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link } from "react-router";
import { requestPasswordReset, resetPassword } from "../../api/auth";
import { PASSWORD_MAX, PASSWORD_MIN, errorMessage } from "./formHelpers";
import { useTokenFromAddress } from "./useTokenFromAddress";

/**
 * S01 비밀번호 재설정. 1단계: 메일 요청(항상 같은 안내). 2단계: 메일 링크(`#token=…`, 30분)로 들어와 새 비밀번호 입력.
 */
export function PasswordResetPage() {
  const token = useTokenFromAddress();

  // key: 다른 링크를 다시 열면 입력 상태를 새로 시작한다.
  return token === null ? <RequestStep /> : <ConfirmStep key={token} token={token} />;
}

function RequestStep() {
  const [email, setEmail] = useState("");
  const mutation = useMutation({ mutationFn: () => requestPasswordReset(email) });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    mutation.mutate();
  }

  return (
    <main className="auth">
      <h1>비밀번호 재설정</h1>
      {mutation.isSuccess ? (
        <p role="status">
          가입된 주소라면 재설정 메일을 보냈습니다. 30분 안에 메일의 링크를 눌러 주세요.
        </p>
      ) : (
        <form onSubmit={onSubmit} noValidate>
          <label htmlFor="reset-email">이메일</label>
          <input
            id="reset-email"
            type="email"
            autoComplete="email"
            required
            value={email}
            onChange={(event) => setEmail(event.target.value)}
          />
          {mutation.isError && (
            <p className="form-error" role="alert">
              {errorMessage(mutation.error)}
            </p>
          )}
          <button type="submit" disabled={mutation.isPending || email === ""}>
            {mutation.isPending ? "보내는 중…" : "재설정 메일 보내기"}
          </button>
        </form>
      )}
      <p className="auth-links">
        <Link to="/login">로그인으로</Link>
      </p>
    </main>
  );
}

function ConfirmStep({ token }: { token: string }) {
  const [password, setPassword] = useState("");
  const [passwordAgain, setPasswordAgain] = useState("");
  const [localError, setLocalError] = useState<string | null>(null);
  const mutation = useMutation({ mutationFn: () => resetPassword(token, password) });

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

  if (mutation.isSuccess) {
    return (
      <main className="auth">
        <h1>비밀번호 재설정</h1>
        <p role="status">비밀번호를 바꿨습니다. 모든 기기에서 로그아웃되었으니 새 비밀번호로 로그인해 주세요.</p>
        <p className="auth-links">
          <Link to="/login">로그인으로</Link>
        </p>
      </main>
    );
  }

  const shownError = localError ?? (mutation.isError ? errorMessage(mutation.error) : null);

  return (
    <main className="auth">
      <h1>새 비밀번호 정하기</h1>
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
          {PASSWORD_MIN}~{PASSWORD_MAX}자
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
          {mutation.isPending ? "변경 중…" : "변경하고 모든 기기에서 로그아웃"}
        </button>
      </form>
      <p className="auth-links">
        <Link to="/password-reset" reloadDocument>
          재설정 메일 다시 요청하기
        </Link>
      </p>
    </main>
  );
}
