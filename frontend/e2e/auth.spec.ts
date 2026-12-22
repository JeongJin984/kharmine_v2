import { randomBytes } from "node:crypto";
import { type APIRequestContext, expect, test } from "@playwright/test";

// 가입 → 메일 확인 → 로그인 → 세션 확인 → 로그아웃 (AT-01, S01·S13). 메일은 로컬 Mailpit에서 읽는다.
const MAILPIT = process.env.E2E_MAILPIT_URL ?? "http://localhost:8025";

async function linkFromMail(request: APIRequestContext, to: string, pathPrefix: string): Promise<string> {
  for (let attempt = 0; attempt < 20; attempt++) {
    const search = await request.get(`${MAILPIT}/api/v1/search`, { params: { query: `to:${to}` } });
    const messages = ((await search.json()) as { messages: { ID: string }[] }).messages;
    for (const summary of messages) {
      const message = (await (await request.get(`${MAILPIT}/api/v1/message/${summary.ID}`)).json()) as { Text: string };
      const match = message.Text.match(new RegExp(`https?://\\S+${pathPrefix}#token=\\S+`));
      if (match) {
        return match[0];
      }
    }
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(`No mail with a ${pathPrefix} link arrived`);
}

test("sign up, confirm by mail, log in, see own session, log out", async ({ page, request }) => {
  const id = randomBytes(4).toString("hex");
  const email = `e2e-${id}@example.com`;
  const nickname = `브라우저${id}`;
  const password = `browser flow ${randomBytes(6).toString("hex")}`;

  // 로그인하지 않고 첫 화면을 열면 로그인으로 간다.
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();

  await page.getByRole("link", { name: "회원가입" }).click();
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByLabel("비밀번호 확인").fill(password);
  await page.getByLabel("닉네임").fill(nickname);
  await page.getByRole("button", { name: "가입하고 확인 메일 받기" }).click();
  await expect(page.getByText("확인 메일을 보냈습니다")).toBeVisible();

  // 확인 전에는 로그인할 수 없다.
  await page.goto("/login");
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호").fill(password);
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("alert")).toContainText("이메일 확인이 필요합니다");

  // 메일의 링크로 확인한다. 토큰은 주소에서 바로 사라진다.
  const link = await linkFromMail(request, email, "/verify-email");
  await page.goto(link);
  await expect(page.getByText("이메일 확인이 끝났습니다")).toBeVisible();
  expect(new URL(page.url()).hash).toBe("");

  // 틀린 비밀번호는 같은 문구로 거부된다.
  await page.getByRole("link", { name: "로그인으로" }).click();
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호").fill("definitely not the password");
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("alert")).toContainText("이메일 또는 비밀번호가 올바르지 않습니다");

  await page.getByLabel("비밀번호").fill(password);
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("heading", { name: `${nickname} 님, 환영합니다` })).toBeVisible();

  // 세션 쿠키는 스크립트에서 읽을 수 없고, 브라우저 저장소에 토큰이 없다.
  expect(await page.evaluate(() => document.cookie)).not.toContain("KHARMINE_SESSION");
  expect(await page.evaluate(() => window.localStorage.length + window.sessionStorage.length)).toBe(0);

  await page.getByRole("link", { name: "보안 설정", exact: true }).click();
  await expect(page.getByRole("heading", { name: "로그인된 기기" })).toBeVisible();
  await expect(page.getByRole("cell", { name: /\(이 기기\)/ })).toBeVisible();

  // 새로 고쳐도 로그인 상태가 유지된다.
  await page.reload();
  await expect(page.getByRole("heading", { name: "보안" })).toBeVisible();

  await page.getByRole("button", { name: "로그아웃" }).click();
  await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
  await page.goto("/settings/security");
  await expect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
});

test("password reset by mail signs the user out everywhere", async ({ page, request, browser }) => {
  const id = randomBytes(4).toString("hex");
  const email = `e2e-reset-${id}@example.com`;
  const password = `first passphrase ${randomBytes(6).toString("hex")}`;
  const newPassword = `second passphrase ${randomBytes(6).toString("hex")}`;

  await page.goto("/signup");
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByLabel("비밀번호 확인").fill(password);
  await page.getByLabel("닉네임").fill(`재설정${id}`);
  await page.getByRole("button", { name: "가입하고 확인 메일 받기" }).click();
  await page.goto(await linkFromMail(request, email, "/verify-email"));
  await expect(page.getByText("이메일 확인이 끝났습니다")).toBeVisible();

  // 다른 기기에서 로그인해 둔다.
  const otherDevice = await browser.newContext();
  const otherPage = await otherDevice.newPage();
  await otherPage.goto("/login");
  await otherPage.getByLabel("이메일").fill(email);
  await otherPage.getByLabel("비밀번호").fill(password);
  await otherPage.getByRole("button", { name: "로그인" }).click();
  await expect(otherPage.getByRole("heading", { name: /환영합니다/ })).toBeVisible();

  await page.goto("/password-reset");
  await page.getByLabel("이메일").fill(email);
  await page.getByRole("button", { name: "재설정 메일 보내기" }).click();
  await expect(page.getByText("가입된 주소라면 재설정 메일을 보냈습니다")).toBeVisible();

  await page.goto(await linkFromMail(request, email, "/password-reset"));
  await expect(page.getByRole("heading", { name: "새 비밀번호 정하기" })).toBeVisible();
  expect(new URL(page.url()).hash).toBe("");
  await page.getByLabel("새 비밀번호", { exact: true }).fill(newPassword);
  await page.getByLabel("새 비밀번호 확인").fill(newPassword);
  await page.getByRole("button", { name: "변경하고 모든 기기에서 로그아웃" }).click();
  await expect(page.getByText("비밀번호를 바꿨습니다")).toBeVisible();

  // 다른 기기는 다음 요청에서 로그아웃된다.
  await otherPage.reload();
  await expect(otherPage.getByRole("heading", { name: "로그인" })).toBeVisible();
  await otherDevice.close();

  await page.getByRole("link", { name: "로그인으로" }).click();
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호").fill(newPassword);
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("heading", { name: /환영합니다/ })).toBeVisible();
});
