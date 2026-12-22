import { Link } from "react-router";

export function NotFoundPage() {
  return (
    <main>
      <h1>페이지를 찾을 수 없습니다</h1>
      <p>
        <Link to="/">처음으로 돌아가기</Link>
      </p>
    </main>
  );
}
