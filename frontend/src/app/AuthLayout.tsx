import { Outlet } from "react-router";
import { Landscape } from "../shared/Landscape";
import { Brand } from "../shared/Brand";

export function AuthLayout() {
  return (
    <div className="auth-layout">
      <div className="auth-panel">
        <div className="auth-cover">
          <Brand />
          <Landscape />
        </div>
        <Outlet />
      </div>
    </div>
  );
}
