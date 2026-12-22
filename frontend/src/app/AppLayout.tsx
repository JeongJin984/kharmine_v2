import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Link, Navigate, Outlet, useNavigate } from "react-router";
import { logout } from "../api/auth";
import { errorMessage } from "../features/auth/formHelpers";
import { ME_QUERY_KEY, useMe } from "../features/auth/useMe";
import { DemoPriceBanner } from "../shared/MarketBar";

/**
 * 로그인한 사용자용 틀. 로그인하지 않았으면 로그인 화면으로 보낸다.
 * 여기서의 확인은 화면 이동용일 뿐이고, 접근 통제는 서버가 매 요청 한다(INV-17).
 */
export function AppLayout() {
  const me = useMe();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const signOut = useMutation({
    mutationFn: logout,
    onSettled: async () => {
      // 다른 사용자가 같은 브라우저를 쓸 때 이전 사용자의 데이터가 남지 않게 한다.
      queryClient.clear();
      await navigate("/login", { replace: true });
    },
  });

  if (me.isPending) {
    return (
      <main>
        <p role="status">불러오는 중…</p>
      </main>
    );
  }
  if (me.isError) {
    return (
      <main>
        <p className="form-error" role="alert">
          {errorMessage(me.error)}{" "}
          <button type="button" className="link" onClick={() => void queryClient.invalidateQueries({ queryKey: ME_QUERY_KEY })}>
            다시 시도
          </button>
        </p>
      </main>
    );
  }
  if (me.data === null) {
    return <Navigate to="/login" replace />;
  }

  return (
    <>
      <DemoPriceBanner />
      <header className="app-header no-print">
        <Link to="/" className="brand">
          Kharmine
        </Link>
        <nav aria-label="주 메뉴">
          <Link to="/">대시보드</Link>
          <Link to="/accounts">계좌</Link>
          <Link to="/assets">자산</Link>
          <Link to="/transactions">거래내역</Link>
          <Link to="/portfolios">포트폴리오</Link>
          <Link to="/reports">리포트</Link>
          <Link to="/community">커뮤니티</Link>
          <Link to="/settings/profile">설정</Link>
          <Link to="/settings/security">보안 설정</Link>
        </nav>
        <span className="who">{me.data.nickname}</span>
        <button type="button" className="secondary" disabled={signOut.isPending} onClick={() => signOut.mutate()}>
          로그아웃
        </button>
      </header>
      <Outlet />
    </>
  );
}
