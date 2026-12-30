import { expect, test } from "@playwright/test";
import { ADMIN_MISSING, ADMIN_MISSING_MESSAGE, buy, createUserAndLogIn } from "./helpers";

// 계정은 운영자가 만든다. 운영자 계정이 없으면 사용자를 만들 수 없다.
test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

// 거래 입력 → 포트폴리오 생성 → 배정 → 투자 논리 발행 → 리포트 뷰어 → 이탈 확인 → 추가 리포트 발행 (S06~S09, S15~S18).
// 기준 fixture와 같은 구성: X 4,500,000 / Y 2,500,000 / Z 2,000,000 / 현금 1,000,000, 목표 40/30/20/10.
test("allocate assets, publish a plan and see drift against targets, then publish a tagged report", async ({ page, browser }) => {
  test.setTimeout(120_000);
  const nickname = await createUserAndLogIn(page);

  await page.getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByLabel("이름 (1~40자)").fill("E2E 계좌");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await page.getByRole("link", { name: "E2E 계좌" }).click();
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("금액").fill("10000000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "현금 (KRW)" })).toBeVisible();
  await buy(page, "KHX", "가상종목 X", "90", "50000");
  await buy(page, "KHY", "가상종목 Y", "50", "50000");
  await buy(page, "KHZ", "가상종목 Z", "20", "100000");

  // 포트폴리오 만들기.
  await page.getByRole("link", { name: "포트폴리오", exact: true }).click();
  await expect(page.getByText("아직 포트폴리오가 없습니다")).toBeVisible();
  await page.getByLabel("이름").fill("E2E 장기 성장");
  await page.getByRole("button", { name: "새 포트폴리오" }).click();
  await expect(page.getByRole("heading", { level: 1, name: "E2E 장기 성장" })).toBeVisible();
  await expect(page.getByText("배정된 자산이 없습니다.")).toBeVisible();

  // 자산 4개를 전량 배정한다.
  await page.getByRole("link", { name: "배정", exact: true }).click();
  await expect(page.getByText("여러 포트폴리오에 나눌 수 있습니다")).toBeVisible();
  const available = page.getByRole("region", { name: "배정 가능한 자산" });
  await expect(available.getByRole("checkbox")).toHaveCount(4);
  for (const box of await available.getByRole("checkbox").all()) {
    await box.check();
  }
  await page.getByRole("button", { name: "선택한 자산 배정 (4)" }).click();
  const mine = page.getByRole("region", { name: "이 포트폴리오의 배정" });
  await expect(mine.getByRole("button", { name: "해제" })).toHaveCount(4);
  await expect(available).toContainText("모두 이 포트폴리오에 배정했습니다");

  // 개요: 계획이 없으면 목표·이탈 없이 현재 비중만 나온다.
  await page.getByRole("link", { name: "개요", exact: true }).click();
  const summary = page.getByRole("region", { name: "평가 요약" });
  await expect(summary.getByText("10,000,000원")).toBeVisible({ timeout: 30_000 });
  await expect(page.getByRole("row", { name: /가상종목 X/ })).toContainText("계획 없음");

  // 투자 논리 리포트 작성: 합계가 100이 아니면 발행할 수 없다.
  await page.getByRole("link", { name: "투자 논리·계획" }).click();
  await page.getByLabel(/리포트 제목/).fill("E2E 투자 논리");
  for (const [symbol, name] of [["KHX", "가상종목 X"], ["KHY", "가상종목 Y"], ["KHZ", "가상종목 Z"]] as const) {
    await page.getByLabel("종목 추가").fill(symbol);
    await page.getByRole("button", { name: new RegExp(`${name} \\(${symbol}\\)`) }).click();
  }
  await page.getByRole("button", { name: "현금 (KRW) 추가" }).click();
  await page.getByLabel("가상종목 X (KHX) 목표 비중").fill("40");
  await page.getByLabel("가상종목 Y (KHY) 목표 비중").fill("30");
  await page.getByLabel("가상종목 Z (KHZ) 목표 비중").fill("20");
  await page.getByLabel("현금 (KRW) 목표 비중").fill("5");
  // 고친 뒤에는 옛 합계를 보여 주지 않고, 저장하면 서버가 계산한 합계가 나온다.
  await expect(page.getByText("합계는 저장하면 계산합니다.")).toBeVisible();
  await page.getByRole("button", { name: "저장하고 합계 보기" }).click();
  await expect(page.getByText("합계 95%")).toBeVisible();
  await page.getByLabel(/본문/).fill(
    "## 투자 목적\n\n장기 성장.\n\n<script>window.__e2e_xss = true</script>\n\n[나쁜 링크](javascript:window.__e2e_xss=true)\n\n## 핵심 가설\n\nX가 성장한다.\n",
  );
  await page.getByRole("button", { name: "발행" }).click();
  await expect(page.getByRole("alert")).toContainText("합계는 100%");
  await page.getByLabel("현금 (KRW) 목표 비중").fill("10");

  // 미리보기는 저장하지 않고 이 브라우저에서만 그린다.
  await page.getByRole("tab", { name: "리포트 미리보기" }).click();
  await expect(page.getByText("초안 미리보기 — 발행되지 않음")).toBeVisible();
  await expect(page.getByRole("navigation", { name: "목차" }).getByRole("link", { name: "핵심 가설" })).toBeVisible();
  await page.getByRole("tab", { name: "편집" }).click();
  await page.getByRole("button", { name: "발행" }).click();

  // 발행하면 리포트 뷰어로 간다. 목표 표가 들어 있고, 본문의 스크립트·위험한 링크는 동작하지 않는다.
  await expect(page.getByRole("heading", { level: 1, name: "E2E 투자 논리" })).toBeVisible({ timeout: 20_000 });
  await expect(page).toHaveURL(/\/plans\/1\/report$/);
  const targets = page.getByRole("table", { name: "목표 비중" });
  await expect(targets.getByRole("row", { name: /가상종목 X/ })).toContainText("40");
  await expect(page.getByText("최초 계획 수립")).toBeVisible();
  await expect(page.getByRole("link", { name: "나쁜 링크" })).toHaveCount(0);
  expect(await page.evaluate(() => (window as unknown as { __e2e_xss?: boolean }).__e2e_xss)).toBeUndefined();
  expect(await page.locator("script").evaluateAll((scripts) => scripts.filter((s) => s.textContent?.includes("__e2e_xss")).length)).toBe(0);
  await page.getByRole("navigation", { name: "목차" }).getByRole("link", { name: "핵심 가설" }).click();
  await expect(page).toHaveURL(/#sec-2$/);

  // 현재 평가: 현재 45/25/20/10, 이탈 +5/−5/0/0 %p, X·Y 허용 초과.
  await page.getByRole("link", { name: "현재 평가 보기" }).click();
  const rowX = page.getByRole("row", { name: /가상종목 X/ });
  await expect(rowX).toContainText("+5%p", { timeout: 30_000 });
  await expect(rowX).toContainText("허용 초과");
  await expect(rowX).toContainText("4,500,000원");
  await expect(page.getByRole("row", { name: /가상종목 Y/ })).toContainText("-5%p");
  const rowZ = page.getByRole("row", { name: /가상종목 Z/ });
  await expect(rowZ).toContainText("0%p");
  await expect(rowZ).toContainText("범위 안");
  await expect(page.getByRole("row", { name: /현금 \(KRW\)/ })).toContainText("범위 안");
  await expect(summary.getByText("허용 초과 2 / 4 항목")).toBeVisible();
  await expect(summary.getByText("모의 시세")).toBeVisible();

  // 추가 리포트: 분석 템플릿 + 직접 적은 태그.
  await page.getByRole("link", { name: "+ 새 리포트" }).click();
  await page.getByLabel(/^태그 \(/).fill("분석");
  await page.getByLabel(/^태그 \(/).press("Enter");
  await page.screenshot({ path: test.info().outputPath("new-report.png"), fullPage: true });
  await page.getByRole("button", { name: "초안 만들기" }).click();
  await page.getByLabel("제목 (발행 시 필수, 120자)").fill("E2E 분석 리포트");
  await expect(page.getByLabel(/본문/)).toHaveValue(/## 요약/);
  await page.getByRole("button", { name: "발행" }).click();
  await expect(page.getByRole("heading", { level: 1, name: "E2E 분석 리포트" })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText("r1", { exact: true })).toBeVisible();
  await expect(page.getByText("v1", { exact: true })).toBeVisible();

  // 리포트 목록: 맨 위 고정 투자 논리 + 방금 발행한 리포트. 태그로 거르면 주소에 남는다.
  await page.getByRole("link", { name: "리포트 목록" }).click();
  await expect(page.getByRole("region", { name: "투자 논리 리포트" })).toContainText("E2E 투자 논리");
  const row = page.getByRole("row", { name: /E2E 분석 리포트/ });
  await expect(row).toContainText("r1");
  await row.getByRole("button", { name: "#분석" }).click();
  await expect(page).toHaveURL(/\?tag=[0-9a-f-]{36}$/);
  await expect(page.getByRole("row", { name: /E2E 분석 리포트/ })).toBeVisible();
  await page.reload();
  await expect(page.getByRole("row", { name: /E2E 분석 리포트/ })).toBeVisible();

  // 내 리포트(프로필 메뉴)에서 공개하면 리포트 페이지에서 태그·포트폴리오 이름으로 찾는다.
  await page.getByRole("button", { name: / 님$/ }).click();
  await page.screenshot({ path: "test-results/profile-menu.png" });
  await page.getByRole("link", { name: "내 리포트", exact: true }).click();
  await page.getByRole("combobox", { name: /^포트폴리오/ }).selectOption({ label: "E2E 장기 성장" });
  const myReport = page.getByRole("row", { name: /E2E 분석 리포트/ });
  await expect(myReport).toContainText("비공개");
  await page.screenshot({ path: "test-results/my-reports.png", fullPage: true });
  await myReport.getByRole("button", { name: "공개", exact: true }).click();
  await expect(page.getByRole("dialog")).toContainText("목표 비중과 투자 논리");
  await page.screenshot({ path: "test-results/share-dialog.png" });
  await page.getByRole("button", { name: "공개하기" }).click();
  await expect(myReport.getByRole("button", { name: "비공개로" })).toBeVisible();
  await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "리포트", exact: true }).click();
  await page.getByLabel("태그 검색").fill("분석");
  await page.getByLabel("포트폴리오·리포트 제목 검색").fill("E2E 장기");
  await page.getByRole("button", { name: "검색", exact: true }).last().click();
  await expect(page).toHaveURL(/\/reports\?q=.*&tag=/);
  const shared = page.getByRole("row", { name: /E2E 분석 리포트/ }).first();
  await expect(shared).toContainText("E2E 장기 성장");
  await expect(page.getByRole("tab")).toHaveCount(0);
  await page.screenshot({ path: "test-results/shared-reports.png", fullPage: true });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: "test-results/shared-reports-narrow.png" });
  await page.setViewportSize({ width: 1280, height: 720 });
  await shared.getByRole("link").click();
  await expect(page.getByRole("heading", { level: 1, name: "E2E 분석 리포트" })).toBeVisible();
  await expect(page.getByText("목표 비중")).toHaveCount(0);
  await page.screenshot({ path: "test-results/shared-report.png", fullPage: true });
  const sharedUrl = page.url();

  // 태그 관리.
  await page.getByRole("button", { name: / 님$/ }).click();
  await page.getByRole("link", { name: "내 리포트", exact: true }).click();
  await page.getByRole("link", { name: "태그 관리" }).click();
  await expect(page.getByRole("row", { name: /#분석/ })).toContainText("1");

  // 운영자가 숨기면 리포트 페이지에서 사라지고, 풀면 다시 보인다.
  const adminEmail = process.env.E2E_ADMIN_EMAIL;
  const adminPassword = process.env.E2E_ADMIN_PASSWORD;
  if (!adminEmail || !adminPassword) {
    return;
  }
  const admin = await (await browser.newContext()).newPage();
  admin.on("dialog", (dialog) => void dialog.accept());
  await admin.goto("/admin/login");
  await admin.getByLabel("이메일").fill(adminEmail);
  await admin.getByLabel("비밀번호").fill(adminPassword);
  await admin.getByRole("button", { name: "로그인" }).click();
  const adminMenu = admin.getByRole("navigation", { name: "관리 메뉴" });
  await adminMenu.locator("summary", { hasText: "커뮤니티" }).click();
  await adminMenu.getByRole("link", { name: "공개 리포트", exact: true }).click();
  await admin.getByLabel("검색").fill(nickname);
  await admin.getByRole("button", { name: "검색" }).click();
  await admin.screenshot({ path: "test-results/admin-shared-reports.png" });
  await admin.getByRole("link", { name: "E2E 분석 리포트" }).click();
  await admin.locator("#hide-reason").fill("E2E: 숨기기 확인");
  await admin.screenshot({ path: "test-results/admin-shared-report.png", fullPage: true });
  await admin.getByRole("button", { name: "숨김", exact: true }).click();
  await expect(admin.getByText("리포트를 숨겼습니다.")).toBeVisible();
  await page.goto(sharedUrl);
  await expect(page.getByRole("alert")).toContainText("볼 수 없는 리포트입니다");
  await page.goto("/my/reports");
  await expect(page.getByRole("row", { name: /E2E 분석 리포트/ })).toContainText("운영자가 숨김");
  await admin.locator("#restore-reason").fill("E2E: 되돌리기");
  await admin.getByRole("button", { name: "숨김 풀기" }).click();
  await expect(admin.getByText("리포트 숨김을 풀었습니다.")).toBeVisible();
  await page.goto(sharedUrl);
  await expect(page.getByRole("heading", { level: 1, name: "E2E 분석 리포트" })).toBeVisible();
});
