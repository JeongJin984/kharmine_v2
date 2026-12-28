import { randomBytes } from "node:crypto";
import { type Page, expect, test } from "@playwright/test";
import { buy, signUpAndLogIn } from "./helpers";

// Admin 주요 흐름 (admin TEST 2장): 정지(재인증·확인 대화상자), 그룹 멤버 변경, 수동 실행 → worker 처리.
// 떠 있는 로컬 스택의 운영자 계정이 필요하다: E2E_ADMIN_EMAIL, E2E_ADMIN_PASSWORD (.env의 BOOTSTRAP_ADMIN_*와 같은 값).
// 재시작의 정확한 동작(AT-44)은 worker 통합 테스트가 맡는다. 여기서는 화면 흐름만 본다.
const ADMIN_EMAIL = process.env.E2E_ADMIN_EMAIL;
const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD;

test.skip(!ADMIN_EMAIL || !ADMIN_PASSWORD, "E2E_ADMIN_EMAIL·E2E_ADMIN_PASSWORD가 없어 Admin E2E를 건너뜁니다.");

async function adminLogin(page: Page) {
  await page.goto("/admin/login");
  await page.getByLabel("이메일").fill(ADMIN_EMAIL ?? "");
  await page.getByLabel("비밀번호").fill(ADMIN_PASSWORD ?? "");
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("heading", { name: "운영 현황" })).toBeVisible();
}

/** 재인증 화면이면 비밀번호를 다시 넣고 원래 화면으로 돌아간다. */
async function reauthenticateIfAsked(page: Page) {
  if (page.url().includes("/admin/reauthenticate")) {
    await page.getByLabel("비밀번호").fill(ADMIN_PASSWORD ?? "");
    await page.getByRole("button", { name: "확인" }).click();
  }
}

test("운영자가 사용자를 정지·해제하고, 그룹 멤버를 바꾸고, 수동 시세 갱신을 실행한다", async ({ page, request, browser }) => {
  // 일반 사용자 한 명을 만든다(사용자 앱에서 가입).
  const memberContext = await browser.newContext();
  const memberPage = await memberContext.newPage();
  const nickname = await signUpAndLogIn(memberPage, request);
  // 시세 갱신은 누군가 보유한 종목이 있어야 실행된다. 빈 DB에서도 돌도록 직접 만든다.
  await memberPage.getByRole("link", { name: "계좌", exact: true }).click();
  await memberPage.getByLabel("이름 (1~40자)").fill("E2E 계좌");
  await memberPage.getByRole("button", { name: "계좌 만들기" }).click();
  await memberPage.getByRole("link", { name: "E2E 계좌" }).click();
  await memberPage.getByLabel("유형").selectOption("CASH_IN");
  await memberPage.getByLabel("금액").fill("1000000");
  await memberPage.getByRole("button", { name: "저장", exact: true }).click();
  await expect(memberPage.getByRole("cell", { name: "현금 (KRW)" })).toBeVisible();
  await buy(memberPage, "KHX", "가상종목 X", "1", "50000");

  await adminLogin(page);

  // --- 정지: 재인증 → 확인 대화상자 → 정지, 그리고 해제 ---
  await page.getByRole("navigation", { name: "관리 메뉴" }).getByRole("link", { name: "사용자", exact: true }).click();
  await page.getByLabel("검색").fill(nickname);
  await page.getByRole("button", { name: "검색" }).click();
  await page.getByRole("row", { name: new RegExp(nickname) }).getByRole("link").click();
  await expect(page.getByRole("heading", { name: "사용자 상세" })).toBeVisible();
  // 이 화면에는 금융정보가 없다.
  await expect(page.locator("main")).not.toContainText("평가액");

  page.on("dialog", (dialog) => void dialog.accept());
  await page.locator("#suspend-reason").fill("E2E: 정지 흐름 확인");
  await page.getByRole("button", { name: "정지", exact: true }).click();
  await reauthenticateIfAsked(page);
  await page.locator("#suspend-reason").fill("E2E: 정지 흐름 확인");
  await page.getByRole("button", { name: "정지", exact: true }).click();
  await expect(page.getByText("계정을 정지했습니다.")).toBeVisible();
  await expect(page.locator("main")).toContainText("SUSPENDED");
  // 정지된 사용자의 기존 세션은 다음 요청부터 끊긴다.
  await memberPage.reload();
  await expect(memberPage.getByRole("heading", { name: "로그인" })).toBeVisible();

  await page.locator("#unsuspend-reason").fill("E2E: 해제");
  await page.getByRole("button", { name: "정지 해제" }).click();
  await expect(page.getByText("정지를 해제했습니다.")).toBeVisible();

  // --- 그룹: 만들고 멤버를 더한다 ---
  const code = `E2E_${randomBytes(3).toString("hex").toUpperCase()}`;
  await page.goto("/admin/groups/new");
  await page.getByLabel("코드").fill(code);
  await page.getByLabel("이름").fill("E2E 그룹");
  await page.locator("#reason").fill("E2E: 그룹 만들기");
  await page.getByRole("button", { name: "만들기" }).click();
  await reauthenticateIfAsked(page);
  await expect(page.getByRole("heading", { name: code })).toBeVisible();
  await page.getByLabel(/더할 사용자/).fill(nickname);
  await page.locator("#members-reason").fill("E2E: 멤버 추가");
  await page.getByRole("button", { name: "멤버 저장" }).click();
  await expect(page.getByText("그룹 멤버를 바꿨습니다.")).toBeVisible();
  await expect(page.getByRole("row", { name: new RegExp(nickname) })).toBeVisible();

  // --- 수동 실행: 검증 전용 시세 갱신 → worker가 처리 ---
  await page.goto("/admin/jobs/new");
  await page.getByRole("radio", { name: /PRICE_SYNC/ }).check();
  await page.locator("#reason").fill("E2E: 검증 전용 실행");
  await page.getByRole("button", { name: "검증 전용으로 실행" }).click();
  await reauthenticateIfAsked(page);
  if (page.url().endsWith("/admin/jobs/new")) {
    // 재인증 뒤 폼으로 돌아왔으면 다시 낸다.
    await page.locator("#reason").fill("E2E: 검증 전용 실행");
    await page.getByRole("button", { name: "검증 전용으로 실행" }).click();
  }
  await expect(page.getByText("검증 전용 — 가격·평가·라벨 불변")).toBeVisible();
  await expect
    .poll(async () => {
      await page.reload();
      return (await page.locator("main .lead .status").first().textContent())?.trim();
    }, { timeout: 60_000, intervals: [2_000] })
    .toMatch(/SUCCEEDED|PARTIAL_FAILED/);
  await expect(page.locator("main")).toContainText("SPRING_BATCH");

  await memberContext.close();
});
