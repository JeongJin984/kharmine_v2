import { defineConfig, devices } from "@playwright/test";

// 떠 있는 로컬 스택(./scripts/dev/run.sh up)을 대상으로 돈다. 스택을 여기서 띄우지 않는다.
export default defineConfig({
  testDir: "e2e",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [["list"]],
  timeout: 60_000,
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:8088",
    locale: "ko-KR",
    trace: "retain-on-failure",
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
});
