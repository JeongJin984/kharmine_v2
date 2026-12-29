import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link, Navigate, Outlet, useMatch, useNavigate } from "react-router";
import { logout } from "../api/auth";
import { errorMessage } from "../features/auth/formHelpers";
import { ME_QUERY_KEY, useMe } from "../features/auth/useMe";
import { Brand } from "../shared/Brand";
import { DemoPriceBanner } from "../shared/MarketBar";
import { ProfileMenu } from "../shared/ProfileMenu";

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
        <div className="app-header-top">
          <Brand />
          <HeaderSearch />
          <span className="header-spacer" />
          <ProfileMenu nickname={me.data.nickname}>
            <Link to="/my/reports">내 리포트</Link>
            <Link to="/settings/security">보안 설정</Link>
            <button type="button" disabled={signOut.isPending} onClick={() => signOut.mutate()}>
              로그아웃
            </button>
          </ProfileMenu>
        </div>
        <nav aria-label="주 메뉴" className="main-menu">
          <MenuLink to="/" match="/">
            대시보드
          </MenuLink>
          <MenuLink to="/accounts" match="/accounts/*">
            계좌
          </MenuLink>
          <MenuLink to="/assets" match="/assets">
            자산
          </MenuLink>
          <MenuLink to="/transactions" match="/transactions">
            거래내역
          </MenuLink>
          <MenuLink to="/portfolios" match="/portfolios/*">
            포트폴리오
          </MenuLink>
          <MenuLink to="/reports" match="/reports/*">
            리포트
          </MenuLink>
          <MenuLink to="/community" match="/community/*">
            커뮤니티
          </MenuLink>
          <MenuLink to="/settings/profile" match="/settings/*">
            설정
          </MenuLink>
        </nav>
      </header>
      <Outlet />
    </>
  );
}

/** 상단 메뉴 항목. 지금 보고 있는 메뉴는 밑줄·굵은 글씨와 aria-current로 표시한다(색만으로 구분하지 않음). */
function MenuLink({ to, match, children }: { to: string; match: string; children: string }) {
  const active = useMatch(match) !== null;
  return (
    <Link to={to} aria-current={active ? "page" : undefined}>
      {children}
    </Link>
  );
}

/**
 * 상단 종목 검색 (ui/README 디자인 방향, [추정]). 입력한 글자를 자산 화면(S04)으로 넘기고, 거기서 종목을 골라
 * 종목 필터를 건다. 검색은 종목 마스터 조회(GET /instruments)일 뿐 시세 제공자를 부르지 않는다.
 */
function HeaderSearch() {
  const navigate = useNavigate();
  const [text, setText] = useState("");
  const submit = (event: FormEvent) => {
    event.preventDefault();
    const query = text.trim();
    if (query === "") {
      return;
    }
    setText("");
    void navigate(`/assets?q=${encodeURIComponent(query)}`);
  };
  return (
    <form role="search" className="header-search" onSubmit={submit}>
      <label htmlFor="header-instrument-search" className="visually-hidden">
        종목 검색
      </label>
      <input
        id="header-instrument-search"
        type="search"
        placeholder="종목명 · 코드 검색"
        value={text}
        onChange={(event) => setText(event.target.value)}
      />
      <button type="submit" aria-label="검색">
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" aria-hidden="true">
          <circle cx="10" cy="10" r="7" /><path d="m15 15 6 6" />
        </svg>
      </button>
    </form>
  );
}
