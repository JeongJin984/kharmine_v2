import type { RouteObject } from "react-router";
import { LoginPage } from "../features/auth/LoginPage";
import { PasswordResetPage } from "../features/auth/PasswordResetPage";
import { SignupPage } from "../features/auth/SignupPage";
import { VerifyEmailPage } from "../features/auth/VerifyEmailPage";
import { AccountDetailPage } from "../features/accounts/AccountDetailPage";
import { AccountsPage } from "../features/accounts/AccountsPage";
import { AssetsPage } from "../features/assets/AssetsPage";
import { SecuritySettingsPage } from "../features/settings/SecuritySettingsPage";
import { TransactionsPage } from "../features/transactions/TransactionsPage";
import { AppLayout } from "./AppLayout";
import { HomePage } from "./HomePage";
import { NotFoundPage } from "./NotFoundPage";

// 화면은 마일스톤마다 features/ 아래에 추가한다 (ui/core/KHARMINE_SCREENS.md).
export const routes: RouteObject[] = [
  // 로그인 전 화면 (S01). 상단 메뉴가 없다.
  { path: "/login", element: <LoginPage /> },
  { path: "/signup", element: <SignupPage /> },
  { path: "/verify-email", element: <VerifyEmailPage /> },
  { path: "/password-reset", element: <PasswordResetPage /> },
  // 로그인 후 화면.
  {
    element: <AppLayout />,
    children: [
      { path: "/", element: <HomePage /> },
      { path: "/accounts", element: <AccountsPage /> },
      { path: "/accounts/:accountId", element: <AccountDetailPage /> },
      { path: "/assets", element: <AssetsPage /> },
      { path: "/transactions", element: <TransactionsPage /> },
      { path: "/settings/security", element: <SecuritySettingsPage /> },
    ],
  },
  { path: "*", element: <NotFoundPage /> },
];
