import { randomBytes } from "node:crypto";
import { type Page, expect, test } from "@playwright/test";
import { linkFromMail } from "./helpers";

async function logIn(page: Page, email: string, password: string) {
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByRole("button", { name: "로그인", exact: true }).click();
}

// 거래 정정 → 닉네임 변경 → 계좌 삭제 → 탈퇴 → 다시 로그인 불가 (S05·S13·S14, AUTH-07).
test("correct a trade, rename, delete an account and withdraw", async ({ page, request }) => {
  const id = randomBytes(4).toString("hex");
  const email = `e2e-${id}@example.com`;
  const password = `browser flow ${randomBytes(6).toString("hex")}`;
  await page.goto("/signup");
  await page.getByLabel("이메일").fill(email);
  await page.getByLabel("비밀번호", { exact: true }).fill(password);
  await page.getByLabel("비밀번호 확인").fill(password);
  await page.getByLabel("닉네임").fill(`탈퇴${id}`);
  await page.getByRole("button", { name: "가입하고 확인 메일 받기" }).click();
  await page.goto(await linkFromMail(request, email, "/verify-email"));
  await expect(page.getByText("이메일 확인이 끝났습니다")).toBeVisible();
  await page.getByRole("link", { name: "로그인으로" }).click();
  await logIn(page, email, password);
  await expect(page.getByRole("heading", { name: /환영합니다/ })).toBeVisible();

  await page.getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByLabel("이름 (1~40자)").fill("지울 계좌");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await page.getByRole("link", { name: "지울 계좌" }).click();
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("금액").fill("1000");
  await page.getByRole("button", { name: "저장", exact: true }).click();

  // 정정: 1,000 → 2,500. 이력에 둘 다 남는다.
  const row = page.getByRole("region", { name: "거래 내역" }).getByRole("row", { name: /입금/ });
  await row.getByRole("button", { name: "정정" }).click();
  const form = page.getByRole("form", { name: "거래 정정" });
  await expect(form.getByLabel("금액")).toHaveValue("1000");
  await form.getByLabel("금액").fill("2500");
  await form.getByRole("button", { name: "정정 저장" }).click();
  await expect(row).toContainText("금액 2,500");
  await expect(row).toContainText("(정정됨)");
  await row.getByRole("button", { name: "이력" }).click();
  await expect(page.getByRole("complementary", { name: "거래 이력" })).toContainText("금액 1,000");

  // 계좌 삭제: 이름과 비밀번호가 필요하다.
  await page.getByText("계좌 삭제", { exact: true }).click();
  const removal = page.getByRole("form", { name: "계좌 삭제" });
  await removal.getByLabel(/계좌 이름을 그대로/).fill("지울 계좌");
  await removal.getByLabel("비밀번호 재확인").fill(password);
  await removal.getByRole("button", { name: "계좌와 거래 삭제" }).click();
  await expect(page.getByText("아직 계좌가 없습니다")).toBeVisible();

  await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "설정", exact: true }).click();
  await page.getByLabel(/^닉네임 \(/).fill(`새이름${id}`);
  await page.getByRole("button", { name: "닉네임 변경" }).click();
  await expect(page.getByText(`새이름${id} 님`)).toBeVisible();

  await page.getByRole("link", { name: "계정", exact: true }).click();
  await page.getByLabel(/되돌릴 수 없음을/).check();
  await page.getByLabel("비밀번호 재확인").fill(password);
  await page.getByRole("button", { name: "탈퇴 요청" }).click();
  await expect(page.getByText(/탈퇴 요청을 접수했습니다/)).toBeVisible();

  await logIn(page, email, password);
  await expect(page.getByRole("alert")).toContainText("이메일 또는 비밀번호가 올바르지 않습니다");
});
