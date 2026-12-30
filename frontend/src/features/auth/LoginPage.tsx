import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Navigate, useNavigate, useSearchParams } from "react-router";
import { login } from "../../api/auth";
import { errorMessage } from "./formHelpers";
import { ME_QUERY_KEY, useMe } from "./useMe";

/** S01 로그인. 실패 문구는 서버가 준 것을 그대로 보여 준다(계정 존재 여부를 드러내지 않는 같은 문구). */
export function LoginPage() {
  const me = useMe();
  const navigate = useNavigate();
  const [search] = useSearchParams();
  const queryClient = useQueryClient();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");

  const [visible, setVisible] = useState(false);
  const mutation = useMutation({
    mutationFn: () => login(email, password),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ME_QUERY_KEY });
      await navigate("/", { replace: true });
    },
  });

  if (me.data) {
    return <Navigate to="/" replace />;
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    mutation.mutate();
  }

  return (
    <main className="auth">
      <h1>로그인</h1>
      {search.has("withdrawn") && (
        <p className="form-info" role="status">
          탈퇴 요청을 접수했습니다. 모든 기기에서 로그아웃됐고, 데이터 삭제가 진행됩니다.
        </p>
      )}
      {search.has("password-set") && (
        <p className="form-info" role="status">
          비밀번호를 설정했습니다. 새 비밀번호로 로그인해 주세요.
        </p>
      )}
      <form onSubmit={onSubmit} noValidate>
        <label htmlFor="login-email">이메일</label>
        <input
          id="login-email"
          placeholder="you@example.com"
          type="email"
          autoComplete="username"
          required
          value={email}
          onChange={(event) => setEmail(event.target.value)}
        />
        <label htmlFor="login-password">비밀번호</label>
        <div className="password-field">
          <input
            id="login-password"
            type={visible ? "text" : "password"}
            autoComplete="current-password"
            required
            value={password}
            onChange={(event) => setPassword(event.target.value)}
          />
          <button type="button" className="link" onClick={() => setVisible(!visible)}>
            <span className="visually-hidden">{visible ? "비밀번호 숨기기" : "비밀번호 보기"}</span>
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" aria-hidden="true">
              <path d="M2 12Q12 -3 22 12Q12 27 2 12Z" /><circle cx="12" cy="12" r="3" />
              {visible && <path d="M3 3 21 21" />}
            </svg>
          </button>
        </div>
        {mutation.isError && (
          <p className="form-error" role="alert">
            {errorMessage(mutation.error)}
          </p>
        )}
        <button type="submit" disabled={mutation.isPending || email === "" || password === ""}>
          {mutation.isPending ? "로그인 중…" : "로그인"}
        </button>
      </form>
      <p className="hint">계정은 관리자가 만듭니다. 비밀번호를 잊었다면 관리자에게 설정 링크를 요청하세요.</p>
    </main>
  );
}
