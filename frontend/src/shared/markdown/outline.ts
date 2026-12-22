// 목차·읽기 시간 계산. 서버(common domain의 ReportRules)와 같은 규칙이다.
// 발행본은 서버가 준 목차를 쓰고, 이 함수는 (1) 본문 제목에 서버와 같은 anchor를 붙이고
// (2) 저장하지 않은 초안의 미리보기 목차를 만드는 데 쓴다. 규칙을 바꾸면 양쪽을 함께 바꾼다.
import type { OutlineEntry } from "../../api/portfolios";

const HEADING = /^ {0,3}(#{1,6})\s+(.+?)\s*#*\s*$/;
const FENCE = /^ {0,3}(```+|~~~+)/;
const HEADING_TEXT_MAX = 200;
const CHARS_PER_MINUTE = 500;

export interface HeadingLine extends OutlineEntry {
  /** 1부터 세는 줄 번호. */
  line: number;
}

/**
 * 본문의 모든 ATX 제목(코드 블록 밖)을 순서대로 센다. anchor는 `sec-` + 순번이고 사용자 글자로 만들지 않는다.
 * `level`은 원래 단계 그대로다(1~6).
 */
export function headingLines(markdown: string | null | undefined): HeadingLine[] {
  const result: HeadingLine[] = [];
  if (!markdown) {
    return result;
  }
  let openFence: string | null = null;
  let sequence = 0;
  const lines = markdown.split(/\r\n|\r|\n/);
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index] ?? "";
    const fence = FENCE.exec(line);
    if (fence) {
      const marker = (fence[1] ?? "").charAt(0);
      if (openFence === null) {
        openFence = marker;
      } else if (openFence === marker) {
        openFence = null;
      }
      continue;
    }
    if (openFence !== null) {
      continue;
    }
    const heading = HEADING.exec(line);
    if (!heading) {
      continue;
    }
    sequence += 1;
    const text = Array.from((heading[2] ?? "").trim()).slice(0, HEADING_TEXT_MAX).join("");
    result.push({ level: (heading[1] ?? "").length, text, anchor: `sec-${sequence}`, line: index + 1 });
  }
  return result;
}

/** 목차: 2·3단계 제목만. `#`은 리포트 제목 전용이라 2단계로 낮춘다. */
export function outlineOf(markdown: string | null | undefined): OutlineEntry[] {
  return headingLines(markdown)
    .map((heading) => ({ level: Math.max(2, heading.level), text: heading.text, anchor: heading.anchor }))
    .filter((heading) => heading.level <= 3);
}

/** 한글 기준 분당 약 500자, 최소 1분. */
export function readingMinutes(markdown: string | null | undefined): number {
  const chars = markdown ? Array.from(markdown).length : 0;
  return Math.max(1, Math.ceil(chars / CHARS_PER_MINUTE));
}
