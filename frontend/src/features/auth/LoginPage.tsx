import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, Navigate, useNavigate } from "react-router";
import { login } from "../../api/auth";
import { errorMessage } from "./formHelpers";
import { ME_QUERY_KEY, useMe } from "./useMe";

/** S01 로그인. 실패 문구는 서버가 준 것을 그대로 보여 준다(계정 존재 여부를 드러내지 않는 같은 문구). */
export function LoginPage() {
  const me = useMe();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");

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
      <form onSubmit={onSubmit} noValidate>
        <label htmlFor="login-email">이메일</label>
        <input
          id="login-email"
          type="email"
          autoComplete="username"
          required
          value={email}
          onChange={(event) => setEmail(event.target.value)}
        />
        <label htmlFor="login-password">비밀번호</label>
        <input
          id="login-password"
          type="password"
          autoComplete="current-password"
          required
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
        {mutation.isError && (
          <p className="form-error" role="alert">
            {errorMessage(mutation.error)}
          </p>
        )}
        <button type="submit" disabled={mutation.isPending || email === "" || password === ""}>
          {mutation.isPending ? "로그인 중…" : "로그인"}
        </button>
      </form>
      <p className="auth-links">
        <Link to="/signup">회원가입</Link>
        <Link to="/password-reset">비밀번호 찾기</Link>
      </p>
    </main>
  );
}
