import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

// 개발 서버에서는 같은 출처처럼 보이도록 API·Admin을 프록시한다 (ARCH 3장).
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      "/api/v1": "http://localhost:8080",
      "/admin": "http://localhost:8081",
    },
  },
  test: {
    globals: true,
    environment: "jsdom",
    setupFiles: ["src/test/setup.ts"],
    include: ["src/**/*.test.{ts,tsx}"],
  },
});
