import { expect, test } from "@playwright/test";
import { ADMIN_MISSING, ADMIN_MISSING_MESSAGE, buy, createUserAndLogIn } from "./helpers";

// 계정은 운영자가 만든다. 운영자 계정이 없으면 사용자를 만들 수 없다.
test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

// 한 종목을 두 포트폴리오에 나눠 배정하고, 매도할 때 어느 몫에서 줄일지 고른다 (S08·S14, AT-87·88).
test("split one holding across two portfolios and choose which share a sale reduces", async ({ page }) => {
  test.setTimeout(120_000);
  await createUserAndLogIn(page);
  await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByLabel("이름 (1~40자)").fill("나눌 계좌");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await page.getByRole("link", { name: "나눌 계좌" }).click();
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("금액").fill("10000000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "현금 (KRW)" })).toBeVisible();
  await buy(page, "KHX", "가상종목 X", "100", "50000");

  for (const [name, quantity] of [["장기", "60"], ["단기", "30"]] as const) {
    await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "포트폴리오", exact: true }).click();
    await expect(page.getByRole("button", { name: "새 포트폴리오" })).toBeVisible();
    await page.getByLabel("이름", { exact: true }).fill(name);
    await page.getByRole("button", { name: "새 포트폴리오" }).click();
    await expect(page.getByRole("heading", { level: 1, name })).toBeVisible();
    await page.getByRole("link", { name: "배정", exact: true }).click();
    await page.getByRole("checkbox", { name: /가상종목 X/ }).check();
    await page.getByLabel(/가상종목 X.*배정할 수량/).fill(quantity);
    await page.getByRole("button", { name: "선택한 자산 배정 (1)" }).click();
    await expect(page.getByRole("region", { name: "이 포트폴리오의 배정" })).toContainText(`${quantity} (계좌 보유 100)`);
  }
  const mine = page.getByRole("region", { name: "이 포트폴리오의 배정" });
  await expect(mine).toContainText("1,500,000원", { timeout: 30_000 });

  // 남은 수량보다 많으면 모자란 만큼 살지 묻는다. 취소하면 그대로고, 40까지는 그냥 된다.
  const dialog = page.getByRole("dialog");
  const changeTo = async (quantity: string) => {
    await mine.getByRole("button", { name: "수량 변경" }).click();
    await expect(dialog).toContainText("계좌 보유");
    await dialog.getByLabel("이 계좌에서 담을 수량").fill(quantity);
    await dialog.getByRole("button", { name: "변경", exact: true }).click();
  };
  await changeTo("41");
  await expect(dialog).toContainText("1주가 부족합니다");
  await dialog.getByRole("button", { name: "취소" }).click();
  await expect(mine).toContainText("30 (계좌 보유 100)");
  await changeTo("40");
  await expect(mine).toContainText("40 (계좌 보유 100)");
  await expect(dialog).toHaveCount(0);

  // 음수는 막고, 줄이면 그만큼 매도로 기록한다. 다른 포트폴리오의 몫은 그대로다 (AT-97).
  await mine.getByRole("button", { name: "수량 변경" }).click();
  await dialog.getByLabel("이 계좌에서 담을 수량").fill("-1");
  await expect(dialog.getByRole("button", { name: "변경", exact: true })).toBeDisabled();
  await page.screenshot({ path: test.info().outputPath("share-change.png") });
  await dialog.getByRole("button", { name: "취소" }).click();
  await changeTo("35");
  await expect(dialog.getByRole("heading", { name: "매도하시겠습니까?" })).toBeVisible();
  await expect(dialog.getByLabel("단가")).toHaveValue("50000", { timeout: 15_000 });
  await expect(dialog).toContainText("250,000 KRW");
  await page.screenshot({ path: test.info().outputPath("share-sell.png") });
  await dialog.getByRole("button", { name: "동의하고 매도" }).click();
  await expect(mine).toContainText("35 (계좌 보유 95)");
  // 팔지 않고 배정만 줄이면 미배정으로 돌아간다.
  await changeTo("30");
  await dialog.getByRole("button", { name: "미배정으로 전환" }).click();
  await expect(mine).toContainText("30 (계좌 보유 95)");
  await changeTo("35");
  await expect(mine).toContainText("35 (계좌 보유 95)");
  await page.screenshot({ path: test.info().outputPath("allocations.png"), fullPage: true });

  await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByRole("link", { name: "나눌 계좌" }).click();
  await expect(page.getByRole("row", { name: /가상종목 X \(KHX\)/ }).first()).toContainText("단기 35, 장기 60");
  await page.getByLabel("유형").selectOption("SELL");
  if (await page.getByLabel("종목 (코드나 이름으로 검색)").isVisible()) {
    await page.getByLabel("종목 (코드나 이름으로 검색)").fill("KHX");
    await page.getByRole("button", { name: /가상종목 X/ }).click();
  }
  await page.getByLabel("수량", { exact: true }).fill("25");
  await page.getByLabel("단가").fill("50000");
  await expect(page.getByText("25만큼 더 골라야 저장할 수 있습니다.")).toBeVisible();
  await page.getByLabel("단기 (배정 35)").fill("25");
  await expect(page.getByText(/더 골라야/)).toBeHidden();
  await page.screenshot({ path: test.info().outputPath("sell.png"), fullPage: true });
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("row", { name: /가상종목 X \(KHX\)/ }).first()).toContainText("단기 10, 장기 60");
});
