import type { RouteObject } from "react-router";
import { HomePage } from "./HomePage";
import { NotFoundPage } from "./NotFoundPage";

// 화면은 마일스톤마다 features/ 아래에 추가한다 (ui/core/KHARMINE_SCREENS.md).
export const routes: RouteObject[] = [
  { path: "/", element: <HomePage /> },
  { path: "*", element: <NotFoundPage /> },
];
