import { expect, test } from "@playwright/test";
import { ADMIN_MISSING, ADMIN_MISSING_MESSAGE, createUserAndLogIn } from "./helpers";

// 계정은 운영자가 만든다. 운영자 계정이 없으면 사용자를 만들 수 없다.
test.skip(ADMIN_MISSING, ADMIN_MISSING_MESSAGE);

// 보유 입력 → 라벨 공개 켜기 → 종목 글 → 다른 사용자가 라벨·댓글·신고·차단 (S11~S13, 모의 시세).
test("write an instrument post with self-declared labels; another member comments, reports and blocks", async ({ page, browser }) => {
  test.setTimeout(120_000);
  const authorNickname = await createUserAndLogIn(page);

  // 작성자: X를 전체 자산의 절반(5,000,000 / 10,000,000) 보유.
  await page.getByRole("link", { name: "계좌", exact: true }).click();
  await page.getByLabel("이름 (1~40자)").fill("E2E 계좌");
  await page.getByRole("button", { name: "계좌 만들기" }).click();
  await page.getByRole("link", { name: "E2E 계좌" }).click();
  await page.getByLabel("유형").selectOption("CASH_IN");
  await page.getByLabel("금액").fill("10000000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "현금 (KRW)" })).toBeVisible();
  await page.getByLabel("유형").selectOption("BUY");
  await page.getByLabel("종목 (코드나 이름으로 검색)").fill("KHX");
  await page.getByRole("button", { name: /가상종목 X/ }).click();
  await page.getByLabel("수량").fill("100");
  await page.getByLabel("단가").fill("50000");
  await page.getByRole("button", { name: "저장", exact: true }).click();
  await expect(page.getByRole("cell", { name: "가상종목 X (KHX)", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "시세 갱신" }).click();
  await expect(page.getByText("이 계좌 합계 10,000,000원")).toBeVisible({ timeout: 30_000 });

  // 라벨 공개는 기본 꺼짐이다. 켠다.
  await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "설정", exact: true }).click();
  const consent = page.getByLabel(/종목을 단 글에서 내 보유 라벨 공개/);
  await expect(consent).not.toBeChecked();
  await consent.check();
  await page.getByRole("button", { name: "저장" }).click();
  await expect(page.getByText("저장했습니다.")).toBeVisible();

  // 종목과 태그를 단 글을 쓴다. 본문의 스크립트는 실행되지 않는다.
  await page.getByRole("link", { name: "커뮤니티", exact: true }).click();
  await expect(page.getByRole("heading", { level: 1, name: "커뮤니티" })).toBeVisible();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: "test-results/community-narrow.png" });
  await page.setViewportSize({ width: 1280, height: 720 });
  await page.getByRole("link", { name: "글쓰기" }).click();
  await page.getByLabel(/^태그 \(/).fill("종목");
  await page.getByLabel(/^태그 \(/).press("Enter");
  const tag = `분석${Date.now()}`;
  await page.getByLabel(/^태그 \(/).fill(tag);
  await page.getByLabel(/^태그 \(/).press("Enter");
  await page.getByLabel("종목 (선택)").fill("KHX");
  await page.getByRole("button", { name: /가상종목 X/ }).click();
  const title = `E2E X 이야기 ${Date.now()}`;
  await page.getByLabel("제목 (1~120자)").fill(title);
  await page.getByLabel(/본문/).fill("**굵게** 쓴 본문\n\n<script>window.__e2e_community = true</script>");
  await page.screenshot({ path: "test-results/community-new.png", fullPage: true });
  await page.getByRole("button", { name: "게시" }).click();
  await expect(page.getByRole("heading", { level: 1, name: title })).toBeVisible();
  const article = page.getByRole("article");
  await expect(article.getByText(/고비중\(본인 입력 기준\) · 데모/)).toBeVisible();
  await expect(article.getByText(/^보유 중\(본인 입력\)/)).toBeVisible();
  expect(await page.evaluate(() => (window as unknown as { __e2e_community?: boolean }).__e2e_community)).toBeUndefined();
  // 본인 글에는 수정·삭제가 있고 신고·차단은 없다.
  await expect(article.getByRole("button", { name: "수정" })).toBeVisible();
  await expect(article.getByRole("button", { name: "신고" })).toHaveCount(0);

  // 다른 회원: 목록에서 라벨을 보고, 댓글을 쓰고, 신고하고, 차단한다.
  const context = await browser.newContext();
  const reader = await context.newPage();
  await createUserAndLogIn(reader);
  await reader.getByRole("link", { name: "커뮤니티", exact: true }).click();
  // 태그 일부만 적으면 자동 완성되고, 고르면 바로 걸러진다.
  await reader.getByRole("combobox", { name: "태그 검색" }).fill(tag.slice(0, -2));
  await expect(reader.getByRole("option", { name: new RegExp(tag) })).toBeVisible();
  await reader.screenshot({ path: "test-results/community.png" });
  await reader.getByRole("option", { name: new RegExp(tag) }).click();
  await expect(reader).toHaveURL(/[?]tag=/);
  await expect(reader.getByRole("row")).toHaveCount(2);
  const row = reader.getByRole("row", { name: new RegExp(title) });
  await expect(row).toContainText(authorNickname);
  await expect(row).toContainText("보유 중(본인 입력)");
  // 휴대폰 너비에서는 표만 옆으로 밀리고 페이지는 넘치지 않는다.
  await reader.setViewportSize({ width: 390, height: 844 });
  expect(await reader.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await reader.setViewportSize({ width: 1280, height: 720 });
  await row.getByRole("link", { name: title }).click();
  await expect(reader.getByRole("article").getByText(/서비스가 보유를 확인한 것이 아닙니다/)).toBeVisible();
  // 남의 글은 고칠 수 없다.
  await expect(reader.getByRole("article").getByRole("button", { name: "수정" })).toHaveCount(0);
  await reader.getByRole("textbox", { name: /^댓글 쓰기/ }).fill("잘 읽었습니다");
  await reader.getByRole("button", { name: "댓글 등록" }).click();
  await expect(reader.getByRole("region", { name: "댓글" }).getByText("잘 읽었습니다")).toBeVisible();
  // 읽는 사람은 라벨 공개를 켜지 않았으므로 댓글에 라벨이 없다.
  await expect(reader.getByRole("region", { name: "댓글" }).getByText(/본인 입력\)/)).toHaveCount(0);

  await reader.getByRole("article").getByRole("button", { name: "신고" }).click();
  await reader.getByRole("dialog", { name: "신고" }).getByLabel("스팸").check();
  await reader.getByRole("dialog", { name: "신고" }).getByRole("button", { name: "신고" }).click();
  await expect(reader.getByText("신고를 접수했습니다.")).toBeVisible();

  reader.once("dialog", (dialog) => void dialog.accept());
  await reader.getByRole("article").getByRole("button", { name: "작성자 차단" }).click();
  await expect(reader).toHaveURL(/\/community$/);
  await expect(reader.getByRole("row", { name: new RegExp(title) })).toHaveCount(0);
  // 설정에서 차단을 풀면 다시 보인다.
  await reader.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "설정", exact: true }).click();
  await expect(reader.getByRole("region", { name: "차단한 사용자" })).toContainText(authorNickname);
  await reader.getByRole("button", { name: "차단 해제" }).click();
  await expect(reader.getByText("차단한 사용자가 없습니다.")).toBeVisible();
  await reader.getByRole("link", { name: "커뮤니티", exact: true }).click();
  await expect(reader.getByRole("row", { name: new RegExp(title) })).toBeVisible();
  await context.close();

  // 작성자가 라벨 공개를 끄면 바로 사라진다.
  await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "설정", exact: true }).click();
  await page.getByLabel(/종목을 단 글에서 내 보유 라벨 공개/).uncheck();
  await page.getByRole("button", { name: "저장" }).click();
  await expect(page.getByText("저장했습니다.")).toBeVisible();
  await page.getByRole("link", { name: "커뮤니티", exact: true }).click();
  const own = page.getByRole("row", { name: new RegExp(title) });
  await expect(own).toBeVisible();
  await expect(own).not.toContainText("본인 입력");
});
