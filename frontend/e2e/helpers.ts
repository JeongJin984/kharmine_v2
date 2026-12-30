import { randomBytes } from "node:crypto";
import { type Browser, type Page, expect } from "@playwright/test";

// 가입 화면과 메일이 없다. 계정은 운영자가 Admin 화면에서 만들고, 사용자는 일회용 링크로 비밀번호를 정한다.
// 그래서 사용자가 필요한 테스트는 떠 있는 스택의 운영자 계정이 있어야 한다:
// E2E_ADMIN_EMAIL, E2E_ADMIN_PASSWORD (.env의 BOOTSTRAP_ADMIN_*와 같은 값). 운영자 계정이고 관리자 페이지에만 로그인한다(ADR 0039).
export const ADMIN_EMAIL = process.env.E2E_ADMIN_EMAIL;
export const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD;
export const ADMIN_MISSING = !ADMIN_EMAIL || !ADMIN_PASSWORD;
export const ADMIN_MISSING_MESSAGE =
  "E2E_ADMIN_EMAIL·E2E_ADMIN_PASSWORD가 없어 건너뜁니다. 계정은 운영자가 만들므로 운영자 계정이 필요합니다.";

export interface TestUser {
  email: string;
  nickname: string;
  password: string;
}

export async function adminLogin(page: Page) {
  await page.goto("/admin/login");
  await page.getByLabel("이메일").fill(ADMIN_EMAIL ?? "");
  await page.getByLabel("비밀번호").fill(ADMIN_PASSWORD ?? "");
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("heading", { name: "운영 현황" })).toBeVisible();
}

/** 재인증 화면이면 비밀번호를 다시 넣고 원래 화면으로 돌아간다. */
export async function reauthenticateIfAsked(page: Page) {
  if (page.url().includes("/admin/reauthenticate")) {
    await page.getByLabel("비밀번호").fill(ADMIN_PASSWORD ?? "");
    await page.getByRole("button", { name: "확인" }).click();
  }
}

/**
 * 로그인한 운영자 화면에서 계정을 만들고 비밀번호 설정 링크를 돌려준다(Admin › 사용자 › 새 사용자).
 * 링크는 만든 직후의 응답 화면에만 있다.
 */
export async function createAccountAsAdmin(admin: Page, email: string, nickname: string): Promise<string> {
  const form = admin.locator('form:has([name="nickname"])');
  const submit = async () => {
    await admin.goto("/admin/users/new");
    await form.locator('[name="email"]').fill(email);
    await form.locator('[name="nickname"]').fill(nickname);
    await form.locator('[name="reason"]').fill("E2E: 테스트 계정 만들기");
    await form.locator('button[type="submit"]').click();
  };
  const link = admin.locator('[data-testid="password-link"]');
  await submit();
  if (admin.url().includes("/admin/reauthenticate")) {
    // 재인증하면 폼으로 돌아온다. 폼이 비어 있으므로 다시 낸다.
    await reauthenticateIfAsked(admin);
    await expect(admin).not.toHaveURL(/\/admin\/reauthenticate/);
    await submit();
  }
  await expect(link).toBeVisible();
  // 링크는 글자, 주소(href), 입력란 값 중 어느 것으로 그려져도 읽는다.
  const value = await link.evaluate(
    (node) => (node as HTMLInputElement).value || node.getAttribute("href") || node.textContent || "",
  );
  expect(value).toContain("/password-reset#token=");
  return value.trim();
}

/** 링크의 경로와 토큰만 쓴다(링크의 출처가 테스트 대상 주소와 달라도 같은 스택으로 간다). */
export function passwordLinkPath(link: string): string {
  const url = new URL(link);
  return `${url.pathname}${url.hash}`;
}

/** 비밀번호 설정 링크를 열어 비밀번호를 정한다. 끝나면 로그인 화면이다. */
export async function setPasswordWithLink(page: Page, link: string, password: string) {
  await page.goto(passwordLinkPath(link));
  await expect(page.getByRole("heading", { name: "비밀번호 설정" })).toBeVisible();
  // 토큰은 주소에서 바로 사라진다.
  expect(new URL(page.url()).hash).toBe("");
  await page.getByLabel("새 비밀번호", { exact: true }).fill(password);
  await page.getByLabel("새 비밀번호 확인").fill(password);
  await page.getByRole("button", { name: "비밀번호 설정하기" }).click();
  await expect(page.getByText("비밀번호를 설정했습니다")).toBeVisible();
  await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
}

export function newUserIdentity(nicknamePrefix = "브라우저"): TestUser {
  const id = randomBytes(4).toString("hex");
  return {
    email: `e2e-${id}@example.com`,
    nickname: `${nicknamePrefix}${id}`,
    password: `browser flow ${randomBytes(6).toString("hex")}`,
  };
}

/** 운영자가 계정을 만들고, 사용자가 링크로 비밀번호를 정한 상태까지 만든다. 로그인은 하지 않는다. */
export async function createUser(browser: Browser, nicknamePrefix?: string): Promise<TestUser> {
  const user = newUserIdentity(nicknamePrefix);
  const adminContext = await browser.newContext();
  const userContext = await browser.newContext();
  try {
    const admin = await adminContext.newPage();
    await adminLogin(admin);
    const link = await createAccountAsAdmin(admin, user.email, user.nickname);
    await setPasswordWithLink(await userContext.newPage(), link, user.password);
  } finally {
    await adminContext.close();
    await userContext.close();
  }
  return user;
}

export async function logIn(page: Page, email: string, password: string) {
  await page.goto("/login");
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByRole("button", { name: "로그인", exact: true }).click();
}

/** 새 사용자를 만들어 이 화면에서 로그인시킨다. 닉네임을 돌려준다. */
export async function createUserAndLogIn(page: Page): Promise<string> {
  const browser = page.context().browser();
  if (!browser) {
    throw new Error("A browser is needed to create a user through the admin pages");
  }
  const user = await createUser(browser);
  await logIn(page, user.email, user.password);
  await expect(page.getByRole("heading", { name: `${user.nickname} 님, 환영합니다` })).toBeVisible();
  return user.nickname;
}

/** 계좌 화면에서 종목 매수를 입력한다. */
export async function buy(page: Page, symbol: string, name: string, quantity: string, price: string) {
  await page.getByLabel("유형").selectOption("BUY");
  // 앞 거래에서 고른 종목이 남아 있으면 바꾼다.
  const change = page.getByRole("button", { name: "바꾸기" });
  if (await change.isVisible()) {
    await change.click();
  }
  await page.getByLabel("종목 (코드나 이름으로 검색)").fill(symbol);
  await page.getByRole("button", { name: new RegExp(name) }).click();
  await page.getByLabel("수량").fill(quantity);
  await page.getByLabel("단가").fill(price);
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: `${name} (${symbol})`, exact: true })).toBeVisible();
}
