import { Link } from "react-router";
import { useMe } from "../features/auth/useMe";

/** 로그인 후 첫 화면. 대시보드(S02)는 계좌·시세가 생기는 다음 단계에서 이 자리에 들어온다. */
export function HomePage() {
  const me = useMe();
  return (
    <main>
      <h1>{me.data ? `${me.data.nickname} 님, 환영합니다` : "환영합니다"}</h1>
      <p>계좌와 포트폴리오 화면은 아직 제공되지 않습니다. 지금은 계정과 로그인 기기를 관리할 수 있습니다.</p>
      <p>
        <Link to="/settings/security">보안 설정 열기</Link>
      </p>
    </main>
  );
}
