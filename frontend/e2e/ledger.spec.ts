import { expect, test } from "@playwright/test";
import { ADMIN_MISSING, ADMIN_MISSING_MESSAGE, createUserAndLogIn } from "./helpers";

// 계정은 운영자가 만든다. 운영자 계정이 없으면 사용자를 만들 수 없다.
test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

// 계좌 만들기 → 거래 입력 → 시세 갱신 → 평가 확인 → 거래 삭제 (S02·S03·S04·S05·S14, 모의 시세).
test("record trades in an account and see them valued with demo prices", async ({ page }) => {
  await createUserAndLogIn(page);

  // 모의 시세 환경에서는 배너가 항상 보인다.
  await expect(page.getByText("데모 시세 — 실제 가격이 아닙니다")).toBeVisible();
  await expect(page.getByText("아직 계좌가 없습니다")).toBeVisible();

  await page.getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByLabel("이름 (1~40자)").fill("E2E 계좌");
  await page.getByLabel("기관명 (선택)").fill("테스트 증권");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await page.getByRole("link", { name: "E2E 계좌" }).click();
  await expect(page.getByRole("heading", { name: "E2E 계좌" })).toBeVisible();
  await expect(page.getByText("보유 자산이 없습니다")).toBeVisible();

  // 입금 1,000,000원.
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("금액").fill("1000000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "현금 (KRW)" })).toBeVisible();

  // 가상종목 X 10주 × 50,000원 매수. 저장 전에 결과를 미리 본다.
  await page.getByLabel("유형").selectOption("BUY");
  await page.getByLabel("종목 (코드나 이름으로 검색)").fill("KHX");
  await page.getByRole("button", { name: /가상종목 X/ }).click();
  // 단가는 워커가 받은 현재가로 채워지고, 수량을 넣으면 거래 대금이 나온다.
  await expect(page.getByLabel("단가")).toHaveValue("50000", { timeout: 15_000 });
  await page.getByLabel("수량").fill("30");
  await expect(page.getByText("현금이 500,000 KRW 부족합니다")).toBeVisible();
  await expect(page.getByRole("button", { name: "부족한 만큼 입금으로 기록하고 저장" })).toBeVisible();
  await page.screenshot({ path: test.info().outputPath("shortfall.png"), fullPage: true });
  await page.getByLabel("수량").fill("10");
  await expect(page.getByText("현금이 500,000 KRW 부족합니다")).toBeHidden();
  await expect(page.getByText("500,000 KRW", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "결과 미리보기" }).click();
  await expect(page.getByText("저장하면: 보유 수량 10, 현금 500,000 KRW")).toBeVisible();
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "가상종목 X (KHX)", exact: true })).toBeVisible();

  // 보유보다 많이 팔 수는 없다.
  await page.getByLabel("유형").selectOption("SELL");
  await page.getByLabel("수량").fill("11");
  await page.getByLabel("단가").fill("50000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText("보유 수량보다 많이 줄일 수 없습니다");

  // 가격은 전 사용자가 공유하므로 다른 사용자가 방금 받은 가격이 있으면 바로 평가될 수도 있다.
  // 어느 쪽이든 갱신 버튼을 누르면 평가금액이 나온다(가격이 없을 때의 "계산 불가"는 단위·통합 테스트가 본다).
  await page.getByRole("button", { name: "시세 갱신" }).click();
  await expect(page.getByText("이 계좌 합계 1,000,000원")).toBeVisible({ timeout: 20_000 });
  // 같은 화면의 거래 목록에도 종목명이 있다. 보유 표의 행은 평가 상태("계산됨")로 가른다.
  const holding = page.getByRole("row", { name: /가상종목 X \(KHX\).*계산됨/ });
  await expect(holding).toContainText("500,000원");
  await expect(holding).toContainText("데모");
  // 갱신 버튼은 바로 다시 누를 수 없다.
  await expect(page.getByRole("button", { name: /시세 갱신 \(\d+초 후\)/ })).toBeDisabled();

  // 자산 화면: 전체 합계와 종목별 보기.
  await page.getByRole("link", { name: "자산", exact: true }).click();
  await expect(page.getByText("전체 합계 1,000,000원")).toBeVisible();
  await page.getByLabel("종목별").check();
  await expect(page.getByText(/가상종목 X \(KHX\) · 수량 10 · 평가금액 500,000원/)).toBeVisible();

  // 거래내역: 두 건이 보이고, 매수를 지우면 이력에 삭제로 남는다.
  await page.getByRole("link", { name: "거래내역", exact: true }).click();
  await expect(page.getByRole("row", { name: /매수/ })).toBeVisible();
  await expect(page.getByRole("row", { name: /입금/ })).toBeVisible();
  page.once("dialog", (dialog) => void dialog.accept());
  await page.getByRole("row", { name: /매수/ }).getByRole("button", { name: "삭제" }).click();
  await expect(page.getByRole("row", { name: /매수/ })).toHaveCount(0);

  // 대시보드 합계에는 현금만 남는다(매수를 지웠으므로 현금도 1,000,000으로 돌아온다).
  await page.getByRole("link", { name: "대시보드", exact: true }).click();
  await expect(page.getByRole("region", { name: "전체 자산 요약" }).getByText("1,000,000원", { exact: true })).toBeVisible();
});
