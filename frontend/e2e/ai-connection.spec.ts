import { type APIRequestContext, expect, test } from "@playwright/test";
import { randomBytes } from "node:crypto";
import { linkFromMail } from "./helpers";

async function callTool(request: APIRequestContext, key: string, name: string, args: unknown) {
  const response = await request.post("/mcp", {
    headers: { Authorization: `Bearer ${key}` },
    data: { jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } },
  });
  expect(response.status()).toBe(200);
  const { result } = (await response.json()) as {
    result: { isError: boolean; content: { text: string }[]; structuredContent: Record<string, unknown> };
  };
  return result;
}

// AT-110: 키 만들기 → AI가 계좌·포트폴리오·초안·리포트 작성, 조회, 삭제 → 사용자가 확인·저장 → 키 지우기 (S24, S09, S15).
test("an AI app writes a draft with a key and the user reviews it", async ({ page, request, playwright, baseURL }) => {
  const id = randomBytes(4).toString("hex");
  const email = `e2e-${id}@example.com`;
  const password = `browser flow ${randomBytes(6).toString("hex")}`;
  await page.goto("/signup");
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByLabel("비밀번호 확인").fill(password);
  await page.getByLabel("닉네임").fill(`연결${id}`);
  await page.getByRole("button", { name: "가입하고 확인 메일 받기" }).click();
  await page.goto(await linkFromMail(request, email, "/verify-email"));
  await expect(page.getByText("이메일 확인이 끝났습니다")).toBeVisible();
  await page.getByRole("link", { name: "로그인으로" }).click();
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호").fill(password);
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("heading", { name: /환영합니다/ })).toBeVisible();

  await page.goto("/settings/ai");
  await page.getByLabel(/^이름/).fill("브라우저 테스트");
  await page.getByLabel("비밀번호 재확인").fill(password);
  await page.getByRole("button", { name: "키 만들기" }).click();
  const key = await page.getByLabel("연결 키", { exact: true }).inputValue();
  expect(key).toMatch(/^khm_/);
  await page.getByRole("button", { name: /닫기/ }).click();

  // AI 앱: 브라우저의 쿠키 없이 키만 쓴다.
  const ai = await playwright.request.newContext({ baseURL });
  const found = await callTool(ai, key, "search_instruments", { query: "KHX" });
  const instrumentId = (found.structuredContent.instruments as { instrumentId: string }[])[0]?.instrumentId;
  const account = {
    requestKey: `e2e-${id}`,
    name: "AI 계좌",
    portfolioName: "AI 포트폴리오",
    totalKrw: "100000000",
    weights: [
      { instrumentId, weightPct: "60" },
      { currency: "KRW", weightPct: "40" },
    ],
  };
  // 가격이 없으면 갱신만 접수되므로 같은 요청을 다시 보낸다.
  let created = await callTool(ai, key, "create_virtual_account", account);
  for (let attempt = 0; attempt < 10 && created.isError; attempt++) {
    await new Promise((resolve) => setTimeout(resolve, 2000));
    created = await callTool(ai, key, "create_virtual_account", account);
  }
  expect(created.isError, created.content[0]?.text).toBe(false);
  const portfolioId = created.structuredContent.portfolioId as string;
  const saved = await callTool(ai, key, "save_plan_draft", {
    portfolioId,
    draftVersion: 0,
    reportTitle: "AI와 정리한 계획",
    thesisMarkdown: "## 투자 목적\n\n10년 뒤에 쓸 돈",
    targets: [
      { instrumentId, targetWeightPct: "60" },
      { currency: "KRW", targetWeightPct: "40" },
    ],
  });
  expect(saved.structuredContent.weightSumIs100).toBe(true);
  const seen = await callTool(ai, key, "get_portfolio", { portfolioId });
  expect(Number(seen.structuredContent.totalValueKrw)).toBeGreaterThan(90_000_000);
  expect(seen.structuredContent.items).toHaveLength(2);
  const report = await callTool(ai, key, "create_report", {
    requestKey: `e2e-report-${id}`,
    portfolioId,
    reportTitle: "AI 분석",
    bodyMarkdown: "## 근거",
    tags: ["AI"],
  });
  expect(report.isError, report.content[0]?.text).toBe(false);

  await page.goto(`/portfolios/${portfolioId}/plan`);
  await expect(page.getByText("AI가 쓴 초안입니다")).toBeVisible();
  await expect(page.getByLabel(/^리포트 제목/)).toHaveValue("AI와 정리한 계획");
  await page.screenshot({ path: "test-results/ai-draft.png", fullPage: true });
  await page.getByLabel(/^리포트 제목/).fill("내가 고친 계획");
  await page.getByRole("button", { name: /^(초안 )?저장/ }).first().click();
  await expect(page.getByText("AI가 쓴 초안입니다")).toHaveCount(0);

  await page.goto(`/portfolios/${portfolioId}/reports/${report.structuredContent.reportId as string}/edit`);
  await expect(page.getByText("AI가 쓴 초안입니다")).toBeVisible();
  await page.screenshot({ path: "test-results/ai-report-draft.png", fullPage: true });
  const accounts = await callTool(ai, key, "list_accounts", {});
  const [mine] = accounts.structuredContent.accounts as { accountId: string; version: number; name: string }[];
  const removed = await callTool(ai, key, "delete_virtual_account", {
    accountId: mine?.accountId,
    version: mine?.version,
    confirmName: mine?.name,
  });
  expect(removed.isError, removed.content[0]?.text).toBe(false);
  const left = page.waitForResponse((response) => response.url().includes("/api/v1/accounts") && response.ok());
  await page.goto("/accounts");
  expect(((await (await left).json()) as { data: { items: unknown[] } }).data.items).toHaveLength(0);

  await page.goto("/settings/ai");
  await expect(page.getByRole("button", { name: "브라우저 테스트 키 지우기" })).toBeVisible();
  await page.screenshot({ path: "test-results/ai-settings.png", fullPage: true });
  await page.getByRole("button", { name: "브라우저 테스트 키 지우기" }).click();
  await expect(page.getByText("아직 만든 키가 없습니다.")).toBeVisible();
  const refused = await ai.post("/mcp", {
    headers: { Authorization: `Bearer ${key}` },
    data: { jsonrpc: "2.0", id: 1, method: "ping" },
  });
  expect(refused.status()).toBe(401);
  await ai.dispose();
});
