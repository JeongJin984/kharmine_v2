import { expect, test } from "@playwright/test";
import { ADMIN_MISSING, ADMIN_MISSING_MESSAGE, createUserAndLogIn } from "./helpers";

// 계정은 운영자가 만든다. 운영자 계정이 없으면 사용자를 만들 수 없다.
test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

// 포트폴리오에서 종목을 추가하고, 모자란 만큼 매수·입금으로 기록할지 확인한 뒤 담는다 (S08, AT-89~91).
test("add instruments from the portfolio, agreeing to record the missing purchase and deposit", async ({ page }) => {
  test.setTimeout(120_000);
  await createUserAndLogIn(page);
  const menu = page.getByRole("navigation", { name: "주 메뉴" });
  await menu.getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByLabel("이름 (1~40자)").fill("담을 계좌");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await expect(page.getByRole("link", { name: "담을 계좌" })).toBeVisible();
  await menu.getByRole("link", { name: "포트폴리오", exact: true }).click();
  await expect(page.getByRole("button", { name: "새 포트폴리오" })).toBeVisible();
  await page.getByLabel("이름", { exact: true }).fill("먼저 구성");
  await page.getByRole("button", { name: "새 포트폴리오" }).click();
  await expect(page.getByRole("heading", { level: 1, name: "먼저 구성" })).toBeVisible();

  // 개요는 현황만 보여 준다. 종목 추가는 배정 화면에 있다.
  await expect(page.getByText("배정된 자산이 없습니다.")).toBeVisible();
  await expect(page.getByRole("button", { name: "종목 추가" })).toHaveCount(0);
  await page.getByRole("link", { name: "종목 추가·배정하기" }).click();
  const mine = page.getByRole("region", { name: "이 포트폴리오의 배정" });

  const add = page.getByRole("form", { name: "종목 추가" });
  const pick = async (symbol: string, name: RegExp) => {
    await page.getByRole("button", { name: "종목 추가" }).click();
    await add.getByLabel(/추가할 종목/).fill(symbol);
    await add.getByRole("button", { name }).click();
  };

  // 수량 없이 추가하면 자산은 바뀌지 않는다.
  await pick("KHX", /가상종목 X/);
  await add.getByRole("button", { name: "수량은 나중에" }).click();
  const planned = page.getByRole("list", { name: "아직 보유하지 않은 종목" });
  await expect(planned).toContainText("가상종목 X (KHX)");

  // 모자란 100주를 매수로 기록할지 묻는다. 취소하면 아무것도 바뀌지 않는다.
  await planned.getByRole("button", { name: "수량 담기" }).click();
  await add.getByLabel("이 포트폴리오에 담을 수량").fill("100");
  await add.getByRole("button", { name: "담기", exact: true }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog.getByRole("heading", { name: "자산에 추가하시겠습니까? (매수)" })).toBeVisible();
  await expect(dialog).toContainText("100주가 부족합니다");
  await dialog.getByRole("button", { name: "취소" }).click();
  await expect(planned).toContainText("가상종목 X (KHX)");

  // 단가는 현재가로 채워진다. 현금이 없으므로 입금할지 묻는다.
  await add.getByRole("button", { name: "담기", exact: true }).click();
  await expect(dialog.getByLabel("단가")).toHaveValue("50000", { timeout: 15_000 });
  await expect(dialog).toContainText("현금이 5,000,000 KRW 부족합니다. 입금하시겠습니까?");
  // 입금할지 고르는 동안에는 다른 저장 버튼이 없다.
  await expect(dialog.getByRole("button", { name: "동의하고 추가" })).toHaveCount(0);
  // 담는 단가는 언제나 현재가다(AT-92).
  await expect(dialog.getByLabel("단가")).not.toBeEditable();
  // 스크롤하지 않아도 입금 버튼이 보여야 한다.
  await expect(dialog.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" })).toBeInViewport();
  await page.screenshot({ path: test.info().outputPath("buy.png") });
  await dialog.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }).click();
  await expect(page.getByRole("status").filter({ hasText: "담았습니다" })).toBeVisible();
  await expect(planned).toBeHidden();
  await expect(mine.getByRole("row", { name: /가상종목 X \(KHX\)/ })).toContainText("5,000,000원", { timeout: 30_000 });

  // 미국 종목은 USD로 묻고 환율을 보여 준다.
  await pick("KHUS", /Virtual US ETF/);
  await add.getByLabel("이 포트폴리오에 담을 수량").fill("10");
  await add.getByRole("button", { name: "담기", exact: true }).click();
  await expect(dialog).toContainText(/현금이 [\d,.]+ USD 부족합니다/, { timeout: 15_000 });
  await expect(dialog).toContainText(/환율 1 USD = [\d,.]+ KRW .* 약 [\d,]+원/);
  await page.screenshot({ path: test.info().outputPath("buy-usd.png") });
  await dialog.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }).click();
  await expect(mine.getByRole("row", { name: /Virtual US ETF \(KHUS\)/ })).toBeVisible();

  // 보유보다 많게 바꾸면 모자란 20주만 묻는다.
  const rowX = mine.getByRole("row", { name: /가상종목 X/ });
  await rowX.getByRole("button", { name: "수량 변경" }).click();
  await expect(dialog).toContainText("계좌 보유 100");
  await dialog.getByLabel("이 계좌에서 담을 수량").fill("120");
  await dialog.getByRole("button", { name: "변경", exact: true }).click();
  await expect(dialog).toContainText("20주가 부족합니다");
  await expect(dialog.getByLabel("단가")).toHaveValue("50000", { timeout: 15_000 });
  await dialog.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" }).click();
  await expect(rowX).toContainText(/120 \(계좌 보유 120\)120/);

  // 매수에 다 쓴 달러 현금은 배정할 것이 없으므로 나오지 않는다.
  await expect(page.getByRole("region", { name: "배정 가능한 자산" })).toContainText("모두 이 포트폴리오에 배정했습니다");
  await expect(page.getByRole("checkbox", { name: /현금 \(USD\)/ })).toHaveCount(0);

  // 잔액이 있으면 나오고, 그보다 많이 담으면 모자란 만큼 입금할지 묻는다.
  const allocationsUrl = page.url();
  await menu.getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByRole("link", { name: "담을 계좌" }).click();
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("통화").fill("USD");
  await page.getByLabel("금액").fill("100");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "현금 (USD)" })).toBeVisible();
  await page.goto(allocationsUrl);
  await page.getByRole("checkbox", { name: /현금 \(USD\)/ }).check();
  await page.getByLabel(/현금 \(USD\).*배정할 수량/).fill("500");
  await page.getByRole("button", { name: "선택한 자산 배정 (1)" }).click();
  await expect(dialog.getByRole("heading", { name: "입금하시겠습니까?" })).toBeVisible();
  await expect(dialog).toContainText("400 USD 부족합니다");
  await expect(dialog).toContainText("환율 1 USD =");
  await dialog.getByRole("button", { name: "동의하고 입금" }).click();
  await expect(mine.getByRole("row", { name: /현금 \(USD\)/ })).toContainText("500 (계좌 보유 500)");
  // 현금을 줄이면 출금으로 묻는다 (AT-97).
  await mine.getByRole("row", { name: /현금 \(USD\)/ }).getByRole("button", { name: "수량 변경" }).click();
  await expect(dialog).toContainText("계좌 보유 500");
  await dialog.getByLabel("이 계좌에서 담을 금액").fill("400");
  await dialog.getByRole("button", { name: "변경", exact: true }).click();
  await expect(dialog.getByRole("heading", { name: "출금하시겠습니까?" })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("withdraw.png") });
  await dialog.getByRole("button", { name: "동의하고 출금" }).click();
  await expect(mine.getByRole("row", { name: /현금 \(USD\)/ })).toContainText("400 (계좌 보유 400)");
  await expect(mine.getByRole("row", { name: "통화 (현금)" })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("allocations.png"), fullPage: true });

  // 개요에 담은 단가 대비 수익률이 나온다. 모두 현재가로 샀으니 0%다.
  await page.getByRole("link", { name: "개요", exact: true }).click();
  const overviewX = page.getByRole("table", { name: "구성 항목" }).getByRole("row", { name: /가상종목 X/ });
  await expect(overviewX.getByRole("cell", { name: "50,000 KRW", exact: true })).toBeVisible();
  await expect(overviewX.getByRole("cell", { name: "0%", exact: true })).toBeVisible();
  await expect(page.getByRole("region", { name: "평가 요약" })).toContainText("수익률 0%");
  await page.screenshot({ path: test.info().outputPath("overview.png"), fullPage: true });

  // 목록에도 전체 수익률이 나온다.
  await menu.getByRole("link", { name: "포트폴리오", exact: true }).click();
  await expect(page.getByRole("row", { name: /먼저 구성/ }).getByRole("cell", { name: "0%", exact: true })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("list.png"), fullPage: true });

  // 자산 화면은 종목과 통화를 나눠 보여 준다.
  await menu.getByRole("link", { name: "자산", exact: true }).click();
  await expect(page.getByRole("heading", { name: "통화 (현금)" })).toBeVisible();
  await expect(page.getByRole("cell", { name: "미국 달러" })).toBeVisible();
  // 종목에는 자산의 평단가와 수익률이 나온다(AT-94).
  await expect(page.getByRole("columnheader", { name: "평단가" })).toBeVisible();
  await expect(page.getByRole("row", { name: /가상종목 X/ }).getByRole("cell", { name: "0%", exact: true })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("assets.png"), fullPage: true });
});

// 모자란 만큼을 살 계좌를 매수 창에서 고른다 (S08, AT-95).
test("choose which account buys the missing shares", async ({ page }) => {
  await createUserAndLogIn(page);
  const menu = page.getByRole("navigation", { name: "주 메뉴" });
  await menu.getByRole("link", { name: "계좌", exact: true }).click();
  for (const name of ["첫째 계좌", "둘째 계좌"]) {
    await page.getByLabel("이름 (1~40자)").fill(name);
    await page.getByRole("button", { name: "계좌 만들기" }).click();
    await expect(page.getByRole("link", { name })).toBeVisible();
  }
  await menu.getByRole("link", { name: "포트폴리오", exact: true }).click();
  await page.getByLabel("이름", { exact: true }).fill("두 계좌");
  await page.getByRole("button", { name: "새 포트폴리오" }).click();
  await page.getByRole("link", { name: "종목 추가·배정하기" }).click();
  await page.getByRole("button", { name: "종목 추가" }).click();
  const add = page.getByRole("form", { name: "종목 추가" });
  await add.getByLabel(/추가할 종목/).fill("KHX");
  await add.getByRole("button", { name: /가상종목 X/ }).click();
  await add.getByLabel("계좌").selectOption({ label: "첫째 계좌 (가상)" });
  await add.getByLabel("이 포트폴리오에 담을 수량").fill("100");
  await add.getByRole("button", { name: "담기", exact: true }).click();

  const dialog = page.getByRole("dialog");
  const account = dialog.getByLabel("매수할 계좌");
  const agree = dialog.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" });
  await account.selectOption({ label: "둘째 계좌 (가상)" });
  await expect(agree).toBeInViewport({ timeout: 15_000 });
  await agree.click();
  const mine = page.getByRole("region", { name: "이 포트폴리오의 배정" });
  const rowX = mine.getByRole("row", { name: /가상종목 X/ });
  const shareOf = (name: string) => rowX.getByRole("listitem").filter({ hasText: name });
  await expect(shareOf("둘째 계좌")).toContainText("100 (계좌 보유 100)");

  // 130주로 늘리면서 모자란 30주는 첫째 계좌에서 산다.
  await rowX.getByRole("button", { name: "수량 변경" }).click();
  await expect(dialog).toContainText("계좌 보유 100");
  await dialog.getByLabel("이 계좌에서 담을 수량").fill("130");
  await dialog.getByRole("button", { name: "변경", exact: true }).click();
  await account.selectOption({ label: "첫째 계좌 (가상)" });
  await expect(dialog).toContainText("둘째 계좌에 남은 보유분도 함께 담아 모두 130주가 됩니다.");
  await expect(agree).toBeInViewport({ timeout: 15_000 });
  await page.screenshot({ path: test.info().outputPath("buy-account.png") });
  await agree.click();
  // 한 줄에 계좌별 수량과 총 보유량이 함께 나온다.
  await expect(shareOf("첫째 계좌")).toContainText("30 (계좌 보유 30)");
  await expect(shareOf("둘째 계좌")).toContainText("100 (계좌 보유 100)");
  await expect(rowX.getByRole("cell", { name: "130", exact: true })).toBeVisible();
  await expect(rowX).toContainText("6,500,000원", { timeout: 30_000 });
  await page.screenshot({ path: test.info().outputPath("shares.png"), fullPage: true });

  // 계좌가 여럿이면 어느 계좌에서 줄일지, 해제할지 먼저 고른다.
  await rowX.getByRole("button", { name: "수량 변경" }).click();
  await dialog.getByLabel("계좌", { exact: true }).selectOption({ label: "첫째 계좌 (가상)" });
  await expect(dialog).toContainText("계좌 보유 30");
  await dialog.getByLabel("이 계좌에서 담을 수량").fill("0");
  await dialog.getByRole("button", { name: "변경", exact: true }).click();
  await expect(dialog.getByLabel("단가")).toHaveValue("50000", { timeout: 15_000 });
  await dialog.getByRole("button", { name: "동의하고 매도" }).click();
  await expect(rowX.getByRole("listitem")).toHaveCount(1);
  await expect(shareOf("둘째 계좌")).toContainText("100 (계좌 보유 100)");
});
