import { expect, test } from "@playwright/test";
import {
  ADMIN_MISSING,
  ADMIN_MISSING_MESSAGE,
  adminLogin,
  createAccountAsAdmin,
  createUser,
  logIn,
  newUserIdentity,
  passwordLinkPath,
  setPasswordWithLink,
} from "./helpers";

// 가입 화면과 메일이 없다(S01). 운영자가 계정을 만들고 → 사용자가 일회용 링크로 비밀번호를 정하고 → 로그인한다.

test("the login page offers no sign-up and no mail, and the old screens are gone", async ({ page }) => {
  // 로그인하지 않고 첫 화면을 열면 로그인으로 간다.
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
  await expect(page.getByText("계정은 관리자가 만듭니다")).toBeVisible();
  await expect(page.getByRole("link", { name: "회원가입" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "비밀번호 찾기" })).toHaveCount(0);

  for (const gone of ["/signup", "/verify-email"]) {
    await page.goto(gone);
    await expect(page.getByRole("heading", { name: "페이지를 찾을 수 없습니다" })).toBeVisible();
  }

  // 링크 없이 비밀번호 설정 화면을 열면 안내만 나온다(이메일을 받는 폼이 없다).
  await page.goto("/password-reset");
  await expect(page.getByRole("status")).toContainText("관리자가 준 비밀번호 설정 링크로 열어야 합니다");
  await expect(page.getByLabel("이메일")).toHaveCount(0);
});

test.describe("accounts made by an administrator", () => {
  test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

  test("admin creates an account, the user sets a password with the link, logs in, sees own session, logs out", async ({ page, browser }) => {
    const user = newUserIdentity();
    const adminContext = await browser.newContext();
    const admin = await adminContext.newPage();
    await adminLogin(admin);
    const link = await createAccountAsAdmin(admin, user.email, user.nickname);
    await adminContext.close();

    // 비밀번호를 정하기 전에는 로그인할 수 없다.
    await logIn(page, user.email, user.password);
    await expect(page.getByRole("alert")).toBeVisible();
    await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();

    await setPasswordWithLink(page, link, user.password);

    // 링크는 한 번만 쓸 수 있다.
    const second = await (await browser.newContext()).newPage();
    await second.goto(passwordLinkPath(link));
    await second.getByLabel("새 비밀번호", { exact: true }).fill(`${user.password} again`);
    await second.getByLabel("새 비밀번호 확인").fill(`${user.password} again`);
    await second.getByRole("button", { name: "비밀번호 설정하기" }).click();
    await expect(second.getByRole("alert")).toBeVisible();
    await second.context().close();

    // 틀린 비밀번호는 같은 문구로 거부된다.
    await logIn(page, user.email, "definitely not the password");
    await expect(page.getByRole("alert")).toContainText("이메일 또는 비밀번호가 올바르지 않습니다");

    await page.getByLabel("비밀번호", { exact: true }).fill(user.password);
    await page.getByRole("button", { name: "로그인", exact: true }).click();
    await expect(page.getByRole("heading", { name: `${user.nickname} 님, 환영합니다` })).toBeVisible();

    // 세션 쿠키는 스크립트에서 읽을 수 없고, 브라우저 저장소에 토큰이 없다.
    expect(await page.evaluate(() => document.cookie)).not.toContain("KHARMINE_SESSION");
    expect(await page.evaluate(() => window.localStorage.length + window.sessionStorage.length)).toBe(0);

    await page.getByRole("button", { name: `${user.nickname} 님` }).click();
    await page.getByRole("link", { name: "보안 설정", exact: true }).click();
    await expect(page.getByRole("heading", { name: "로그인된 기기" })).toBeVisible();
    await expect(page.getByRole("cell", { name: /\(이 기기\)/ })).toBeVisible();

    // 새로 고쳐도 로그인 상태가 유지된다.
    await page.reload();
    await expect(page.getByRole("heading", { name: "보안" })).toBeVisible();

    await page.getByRole("button", { name: `${user.nickname} 님` }).click();
    await page.getByRole("button", { name: "로그아웃" }).click();
    await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
    await page.goto("/settings/security");
    await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
  });

  test("a new password link from the administrator signs the user out everywhere", async ({ page, browser }) => {
    const user = await createUser(browser, "재설정");
    const newPassword = `${user.password} second`;

    // 두 기기에서 로그인해 둔다.
    await logIn(page, user.email, user.password);
    await expect(page.getByRole("heading", { name: /환영합니다/ })).toBeVisible();
    const otherDevice = await browser.newContext();
    const otherPage = await otherDevice.newPage();
    await logIn(otherPage, user.email, user.password);
    await expect(otherPage.getByRole("heading", { name: /환영합니다/ })).toBeVisible();

    // 비밀번호를 잊었다고 하면 운영자가 사용자 상세 화면에서 새 링크를 만든다.
    const adminContext = await browser.newContext();
    const admin = await adminContext.newPage();
    admin.on("dialog", (dialog) => void dialog.accept());
    await adminLogin(admin);
    await admin.goto("/admin/users");
    await admin.getByLabel("검색").fill(user.nickname);
    await admin.getByRole("button", { name: "검색" }).click();
    await admin.getByRole("row", { name: new RegExp(user.nickname) }).getByRole("link").click();
    await expect(admin.getByRole("heading", { name: "사용자 상세" })).toBeVisible();
    const form = admin.locator('form[action$="/password-link"]');
    const link = admin.locator('[data-testid="password-link"]');
    const issue = async () => {
      await form.locator('[name="reason"]').fill("E2E: 비밀번호 설정 링크 다시 만들기");
      await form.locator('button[type="submit"]').click();
    };
    await issue();
    if (admin.url().includes("/admin/reauthenticate")) {
      await admin.getByLabel("비밀번호").fill(process.env.E2E_ADMIN_PASSWORD ?? "");
      await admin.getByRole("button", { name: "확인" }).click();
      await expect(admin.getByRole("heading", { name: "사용자 상세" })).toBeVisible();
      await issue();
    }
    await expect(link).toBeVisible();
    const value = await link.evaluate(
      (node) => (node as HTMLInputElement).value || node.getAttribute("href") || node.textContent || "",
    );
    await adminContext.close();

    const fresh = await browser.newContext();
    await setPasswordWithLink(await fresh.newPage(), value.trim(), newPassword);
    await fresh.close();

    // 두 기기 모두 다음 요청에서 로그아웃된다.
    await otherPage.reload();
    await expect(otherPage.getByRole("heading", { name: "로그인" })).toBeVisible();
    await otherDevice.close();
    await page.reload();
    await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();

    // 옛 비밀번호는 안 되고 새 비밀번호로 로그인된다.
    await logIn(page, user.email, user.password);
    await expect(page.getByRole("alert")).toContainText("이메일 또는 비밀번호가 올바르지 않습니다");
    await page.getByLabel("비밀번호", { exact: true }).fill(newPassword);
    await page.getByRole("button", { name: "로그인", exact: true }).click();
    await expect(page.getByRole("heading", { name: /환영합니다/ })).toBeVisible();
  });
});
