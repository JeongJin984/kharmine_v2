import { expect, test } from "@playwright/test";
import { ADMIN_MISSING, ADMIN_MISSING_MESSAGE, createUserAndLogIn } from "./helpers";

// 계정은 운영자가 만든다. 운영자 계정이 없으면 사용자를 만들 수 없다.
test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

// 이름을 다시 입력해야 포트폴리오를 지울 수 있고, 계좌의 자산은 남는다 (S07, AT-117).
test("delete a portfolio by retyping its name", async ({ page }) => {
  await createUserAndLogIn(page);
  await page.goto("/accounts");
  await page.getByLabel("이름 (1~40자)").fill("남을 계좌");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await page.getByRole("link", { name: "남을 계좌" }).click();
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("금액").fill("500000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "현금 (KRW)" })).toBeVisible();

  await page.goto("/portfolios");
  await page.getByLabel("이름").fill("지울 포트폴리오");
  await page.getByRole("button", { name: "새 포트폴리오" }).click();
  await page.getByRole("link", { name: "배정", exact: true }).click();
  await page.getByRole("region", { name: "배정 가능한 자산" }).getByRole("checkbox").check();
  await page.getByRole("button", { name: "선택한 자산 배정 (1)" }).click();
  await expect(page.getByRole("region", { name: "이 포트폴리오의 배정" }).getByRole("button", { name: "해제" })).toHaveCount(1);
  await page.getByRole("link", { name: "개요", exact: true }).click();

  await page.getByRole("button", { name: "포트폴리오 삭제" }).click();
  const dialog = page.getByRole("dialog", { name: "포트폴리오를 삭제하시겠습니까?" });
  const confirm = dialog.getByRole("button", { name: "삭제", exact: true });
  await expect(confirm).toBeDisabled();
  await dialog.getByRole("textbox").fill("지울 포트폴리오");
  await page.screenshot({ path: "test-results/portfolio-delete.png" });
  await confirm.click();

  await expect(page).toHaveURL(/\/portfolios$/);
  await expect(page.getByText("아직 포트폴리오가 없습니다")).toBeVisible();
  await page.goto("/assets");
  await expect(page.getByRole("row", { name: /남을 계좌/ })).toBeVisible();
});
