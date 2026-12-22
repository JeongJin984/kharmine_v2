import { useMutation } from "@tanstack/react-query";
import { type FormEvent, useEffect, useRef, useState } from "react";
import { Link, useLocation } from "react-router";
import { resendVerification, verifyEmail } from "../../api/auth";
import { errorMessage } from "./formHelpers";
import { useTokenFromAddress } from "./useTokenFromAddress";

/**
 * S01 이메일 확인. 메일 링크(`/verify-email#token=…`)로 들어오면 바로 확인하고,
 * 토큰 없이 들어오면(가입 직후) 안내와 재발송을 보여 준다.
 */
export function VerifyEmailPage() {
  const location = useLocation();
  const emailFromSignup = (location.state as { email?: string } | null)?.email ?? "";
  const token = useTokenFromAddress();
  // 같은 토큰을 두 번 보내지 않는다(일회용이다).
  const submitted = useRef<string | null>(null);
  const [email, setEmail] = useState(emailFromSignup);

  const verification = useMutation({ mutationFn: (value: string) => verifyEmail(value) });
  const resend = useMutation({ mutationFn: () => resendVerification(email) });

  useEffect(() => {
    if (token !== null && submitted.current !== token) {
      submitted.current = token;
      verification.mutate(token);
    }
  }, [token, verification]);

  function onResend(event: FormEvent) {
    event.preventDefault();
    resend.mutate();
  }

  const resendForm = (
    <form onSubmit={onResend} noValidate>
      <label htmlFor="verify-email">이메일</label>
      <input
        id="verify-email"
        type="email"
        autoComplete="email"
        required
        value={email}
        onChange={(event) => setEmail(event.target.value)}
      />
      {resend.isError && (
        <p className="form-error" role="alert">
          {errorMessage(resend.error)}
        </p>
      )}
      {resend.isSuccess && (
        <p className="form-info" role="status">
          확인이 필요한 계정이면 메일을 다시 보냈습니다. 메일함을 확인해 주세요.
        </p>
      )}
      <button type="submit" disabled={resend.isPending || email === ""}>
        {resend.isPending ? "보내는 중…" : "확인 메일 다시 보내기"}
      </button>
    </form>
  );

  if (token !== null) {
    return (
      <main className="auth">
        <h1>이메일 확인</h1>
        {(verification.isPending || verification.isIdle) && <p role="status">확인하고 있습니다…</p>}
        {verification.isSuccess && (
          <>
            <p role="status">이메일 확인이 끝났습니다. 이제 로그인할 수 있습니다.</p>
            <p className="auth-links">
              <Link to="/login">로그인으로</Link>
            </p>
          </>
        )}
        {verification.isError && (
          <>
            <p className="form-error" role="alert">
              {errorMessage(verification.error)}
            </p>
            {resendForm}
            <p className="auth-links">
              <Link to="/login">로그인으로</Link>
            </p>
          </>
        )}
      </main>
    );
  }

  return (
    <main className="auth">
      <h1>이메일 확인</h1>
      <p>입력한 주소로 확인 메일을 보냈습니다. 24시간 안에 메일의 링크를 눌러 주세요.</p>
      {resendForm}
      <p className="auth-links">
        <Link to="/login">로그인으로</Link>
      </p>
    </main>
  );
}
