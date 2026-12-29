import { expect, test } from "@playwright/test";
import { signUpAndLogIn } from "./helpers";

// 실물 계좌 연동 (S21, AT-83). 증권사 응답만 가짜로 바꾸고, 저장은 실제 서버가 한다. 실제 키는 쓰지 않는다.
test("import a broker account and turn it into one portfolio", async ({ page, request }) => {
  await signUpAndLogIn(page, request);
  const instrument = await page.evaluate(async () => {
    const response = await fetch("/api/v1/instruments?query=KHX");
    return ((await response.json()) as { data: { items: { id: string; symbol: string }[] } }).data.items[0];
  });
  expect(instrument?.symbol).toBe("KHX");
  await page.route("**/api/v1/account-imports/preview", async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 1_500));
    await route.fulfill({
      json: {
        data: {
          broker: "LS_SEC",
          overseasRead: true,
          holdings: [
            { instrumentId: instrument?.id, market: "XKRX", symbol: "KHX", name: "가상종목 X", currency: "KRW", quantity: "10", averageCost: "40000", unsupportedReason: null },
            { instrumentId: null, market: null, symbol: "KR0001", name: "회사채", currency: "KRW", quantity: "3", averageCost: null, unsupportedReason: "NOT_A_STOCK" },
          ],
          cash: [{ currency: "KRW", amount: "500000" }],
        },
        meta: { requestId: "e2e" },
      },
    });
  });

  await page.getByRole("link", { name: "포트폴리오", exact: true }).click();
  // 버튼은 제목 바로 옆에 있고, 안내는 누르면 뜨는 창에만 있다.
  const start = page.getByRole("button", { name: "실물 계좌 연동하기" });
  await page.screenshot({ path: test.info().outputPath("portfolios.png") });
  await expect(page.getByText("자동으로 갱신되지는 않습니다")).toHaveCount(0);
  await start.click();
  await expect(page.getByRole("dialog")).toContainText("자동으로 갱신되지는 않습니다");
  await page.screenshot({ path: test.info().outputPath("keys.png") });
  await page.getByLabel(/^앱키/).fill("fake-app-key-0000");
  await page.getByLabel(/^시크릿키/).fill("fake-app-secret-0000");
  await page.getByRole("button", { name: "불러오기", exact: true }).click();
  await expect(page.getByText("불러오는 중…")).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("loading.png") });
  await expect(page.getByRole("heading", { name: "예상 포트폴리오 구성" })).toBeVisible();
  await expect(page.getByText("제외: 주식·ETF가 아님")).toBeVisible();
  await page.getByLabel("가상종목 X (KHX) 수량").fill("20");
  await page.getByLabel("현금 (KRW) 금액").fill("1,000,000");
  await page.screenshot({ path: test.info().outputPath("preview.png") });
  await page.getByLabel(/계좌·포트폴리오 이름/).fill("E2E 불러온 계좌");
  await page.getByRole("button", { name: "저장", exact: true }).click();

  await expect(page.getByRole("heading", { level: 1, name: "E2E 불러온 계좌" })).toBeVisible();
  await expect(page.getByRole("region", { name: "평가 요약" }).getByText("2,000,000원")).toBeVisible({ timeout: 30_000 });
  await page.getByRole("link", { name: "계좌", exact: true }).click();
  await expect(page.getByRole("link", { name: "E2E 불러온 계좌" })).toBeVisible();
  await expect(start).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("accounts.png") });
});
