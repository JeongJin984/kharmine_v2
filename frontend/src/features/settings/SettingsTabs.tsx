import { NavLink } from "react-router";

/** S13 설정의 세 화면 사이 이동. */
export function SettingsTabs() {
  return (
    <nav className="tabs" aria-label="설정">
      <NavLink to="/settings/profile">프로필</NavLink>
      <NavLink to="/settings/security">보안</NavLink>
      <NavLink to="/settings/account">계정</NavLink>
    </nav>
  );
}
