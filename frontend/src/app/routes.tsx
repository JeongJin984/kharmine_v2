import type { RouteObject } from "react-router";
import { LoginPage } from "../features/auth/LoginPage";
import { PasswordResetPage } from "../features/auth/PasswordResetPage";
import { SignupPage } from "../features/auth/SignupPage";
import { VerifyEmailPage } from "../features/auth/VerifyEmailPage";
import { AccountDetailPage } from "../features/accounts/AccountDetailPage";
import { AccountsPage } from "../features/accounts/AccountsPage";
import { AssetsPage } from "../features/assets/AssetsPage";
import { CommunityPage } from "../features/community/CommunityPage";
import { NewPostPage } from "../features/community/NewPostPage";
import { PostPage } from "../features/community/PostPage";
import { AllocationsPage } from "../features/portfolios/AllocationsPage";
import { HistoryPage } from "../features/portfolios/HistoryPage";
import { PlanEditorPage } from "../features/portfolios/PlanEditorPage";
import { PortfolioDetailPage } from "../features/portfolios/PortfolioDetailPage";
import { PortfoliosPage } from "../features/portfolios/PortfoliosPage";
import { ReviewsPage } from "../features/portfolios/ReviewsPage";
import { ThesisViewerPage } from "../features/portfolios/ThesisViewerPage";
import { NewReportPage, ReportEditorPage } from "../features/reports/ReportEditorPage";
import { ReportViewerPage } from "../features/reports/ReportViewerPage";
import { MyReportsPage, PortfolioReportsPage } from "../features/reports/ReportsPages";
import { SharedReportPage, SharedReportsPage } from "../features/reports/SharedReportsPages";
import { TagsPage } from "../features/reports/TagsPage";
import { AccountSettingsPage } from "../features/settings/AccountSettingsPage";
import { AiSettingsPage } from "../features/settings/AiSettingsPage";
import { ProfileSettingsPage } from "../features/settings/ProfileSettingsPage";
import { SecuritySettingsPage } from "../features/settings/SecuritySettingsPage";
import { TransactionsPage } from "../features/transactions/TransactionsPage";
import { AuthLayout } from "./AuthLayout";
import { AppLayout } from "./AppLayout";
import { HomePage } from "./HomePage";
import { NotFoundPage } from "./NotFoundPage";

// 화면은 마일스톤마다 features/ 아래에 추가한다 (ui/core/KHARMINE_SCREENS.md).
export const routes: RouteObject[] = [
  // 로그인 전 화면 (S01). 상단 메뉴가 없다.
  {
    element: <AuthLayout />,
    children: [
      { path: "/login", element: <LoginPage /> },
      { path: "/signup", element: <SignupPage /> },
      { path: "/verify-email", element: <VerifyEmailPage /> },
      { path: "/password-reset", element: <PasswordResetPage /> },
    ],
  },
  // 로그인 후 화면.
  {
    element: <AppLayout />,
    children: [
      { path: "/", element: <HomePage /> },
      { path: "/accounts", element: <AccountsPage /> },
      { path: "/accounts/:accountId", element: <AccountDetailPage /> },
      { path: "/assets", element: <AssetsPage /> },
      { path: "/transactions", element: <TransactionsPage /> },
      // 포트폴리오 (S06~S10, S15).
      { path: "/portfolios", element: <PortfoliosPage /> },
      { path: "/portfolios/:portfolioId", element: <PortfolioDetailPage /> },
      { path: "/portfolios/:portfolioId/allocations", element: <AllocationsPage /> },
      { path: "/portfolios/:portfolioId/plan", element: <PlanEditorPage /> },
      { path: "/portfolios/:portfolioId/plans/:versionNumber/report", element: <ThesisViewerPage /> },
      { path: "/portfolios/:portfolioId/history", element: <HistoryPage /> },
      { path: "/portfolios/:portfolioId/reviews", element: <ReviewsPage /> },
      // 추가 리포트·태그 (S16~S20, S22, S23).
      { path: "/portfolios/:portfolioId/reports", element: <PortfolioReportsPage /> },
      { path: "/portfolios/:portfolioId/reports/new", element: <NewReportPage /> },
      { path: "/portfolios/:portfolioId/reports/:reportId", element: <ReportViewerPage /> },
      { path: "/portfolios/:portfolioId/reports/:reportId/edit", element: <ReportEditorPage /> },
      { path: "/reports", element: <SharedReportsPage /> },
      { path: "/reports/:reportId", element: <SharedReportPage /> },
      { path: "/my/reports", element: <MyReportsPage /> },
      { path: "/settings/tags", element: <TagsPage /> },
      // 커뮤니티·라벨 (S11~S13).
      { path: "/community", element: <CommunityPage /> },
      { path: "/community/new", element: <NewPostPage /> },
      { path: "/community/posts/:postId", element: <PostPage /> },
      { path: "/settings/profile", element: <ProfileSettingsPage /> },
      { path: "/settings/security", element: <SecuritySettingsPage /> },
      { path: "/settings/ai", element: <AiSettingsPage /> },
      { path: "/settings/account", element: <AccountSettingsPage /> },
    ],
  },
  { path: "*", element: <NotFoundPage /> },
];
