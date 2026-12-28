import { randomBytes } from "node:crypto";
import { type APIRequestContext, type Page, expect } from "@playwright/test";

const MAILPIT = process.env.E2E_MAILPIT_URL ?? "http://localhost:8025";

/** 로컬 Mailpit에서 그 주소로 온 메일의 링크를 찾는다. */
export async function linkFromMail(request: APIRequestContext, to: string, pathPrefix: string): Promise<string> {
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

/** 새 사용자를 가입·확인·로그인시킨다. 닉네임을 돌려준다. */
export async function signUpAndLogIn(page: Page, request: APIRequestContext): Promise<string> {
  const id = randomBytes(4).toString("hex");
  const email = `e2e-${id}@example.com`;
  const nickname = `브라우저${id}`;
  const password = `browser flow ${randomBytes(6).toString("hex")}`;
  await page.goto("/signup");
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByLabel("비밀번호 확인").fill(password);
  await page.getByLabel("닉네임").fill(nickname);
  await page.getByRole("button", { name: "가입하고 확인 메일 받기" }).click();
  await expect(page.getByText("확인 메일을 보냈습니다")).toBeVisible();
  await page.goto(await linkFromMail(request, email, "/verify-email"));
  await expect(page.getByText("이메일 확인이 끝났습니다")).toBeVisible();
  await page.getByRole("link", { name: "로그인으로" }).click();
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호").fill(password);
  await page.getByRole("button", { name: "로그인" }).click();
  await expect(page.getByRole("heading", { name: `${nickname} 님, 환영합니다` })).toBeVisible();
  return nickname;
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
