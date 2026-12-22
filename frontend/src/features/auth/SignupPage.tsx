import { useMutation } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, useNavigate } from "react-router";
import { signUp } from "../../api/auth";
import { NICKNAME_MAX, NICKNAME_MIN, PASSWORD_MAX, PASSWORD_MIN, errorMessage } from "./formHelpers";

/** S01 회원가입. 입력 검증은 안내용이고, 최종 판단은 서버가 한다. */
export function SignupPage() {
  const navigate = useNavigate();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [passwordAgain, setPasswordAgain] = useState("");
  const [nickname, setNickname] = useState("");
  const [localError, setLocalError] = useState<string | null>(null);

  const mutation = useMutation({
    mutationFn: () => signUp(email, password, nickname),
    onSuccess: async () => {
      // 다음 화면의 "다시 보내기"에 쓰도록 주소만 넘긴다(저장하지 않는다).
      await navigate("/verify-email", { state: { email } });
    },
  });

  function onSubmit(event: FormEvent) {
    event.preventDefault();
    // 비밀번호는 앞뒤 공백을 떼지 않고 그대로 센다.
    const passwordLength = Array.from(password).length;
    const nicknameLength = Array.from(nickname.trim()).length;
    if (passwordLength < PASSWORD_MIN || passwordLength > PASSWORD_MAX) {
      setLocalError(`비밀번호는 ${PASSWORD_MIN}~${PASSWORD_MAX}자로 입력해 주세요.`);
      return;
    }
    if (password !== passwordAgain) {
      setLocalError("비밀번호 확인이 일치하지 않습니다.");
      return;
    }
    if (nicknameLength < NICKNAME_MIN || nicknameLength > NICKNAME_MAX) {
      setLocalError(`닉네임은 ${NICKNAME_MIN}~${NICKNAME_MAX}자로 입력해 주세요.`);
      return;
    }
    setLocalError(null);
    mutation.mutate();
  }

  const shownError = localError ?? (mutation.isError ? errorMessage(mutation.error) : null);

  return (
    <main className="auth">
      <h1>회원가입</h1>
      <form onSubmit={onSubmit} noValidate>
        <label htmlFor="signup-email">이메일</label>
        <input
          id="signup-email"
          type="email"
          autoComplete="email"
          required
          value={email}
          onChange={(event) => setEmail(event.target.value)}
        />
        <label htmlFor="signup-password">비밀번호</label>
        <input
          id="signup-password"
          type="password"
          autoComplete="new-password"
          required
          aria-describedby="signup-password-hint"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
        <p id="signup-password-hint" className="hint">
          {PASSWORD_MIN}~{PASSWORD_MAX}자
        </p>
        <label htmlFor="signup-password-again">비밀번호 확인</label>
        <input
          id="signup-password-again"
          type="password"
          autoComplete="new-password"
          required
          value={passwordAgain}
          onChange={(event) => setPasswordAgain(event.target.value)}
        />
        <label htmlFor="signup-nickname">닉네임</label>
        <input
          id="signup-nickname"
          type="text"
          autoComplete="nickname"
          required
          aria-describedby="signup-nickname-hint"
          value={nickname}
          onChange={(event) => setNickname(event.target.value)}
        />
        <p id="signup-nickname-hint" className="hint">
          {NICKNAME_MIN}~{NICKNAME_MAX}자, 커뮤니티에 공개됩니다
        </p>
        {shownError && (
          <p className="form-error" role="alert">
            {shownError}
          </p>
        )}
        <button type="submit" disabled={mutation.isPending || email === ""}>
          {mutation.isPending ? "가입 처리 중…" : "가입하고 확인 메일 받기"}
        </button>
      </form>
      <p className="auth-links">
        <Link to="/login">로그인으로</Link>
      </p>
    </main>
  );
}
