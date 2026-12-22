import { render } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { SafeMarkdown } from "./SafeMarkdown";
import { headingLines, outlineOf, readingMinutes } from "./outline";

function html(markdown: string): { container: HTMLElement; text: string } {
  const { container } = render(<SafeMarkdown markdown={markdown} />);
  return { container, text: container.innerHTML };
}

// AT-25: XSS Markdown 무력화. 원시 HTML·script·iframe·이벤트 핸들러·javascript: 링크·외부 이미지.
describe("SafeMarkdown", () => {
  it("does not turn raw HTML into elements", () => {
    const { container } = html(
      [
        "<script>window.__xss = 1</script>",
        "",
        '<iframe src="https://evil.example"></iframe>',
        "",
        '<img src=x onerror="window.__xss = 2">',
        "",
        '<div onclick="window.__xss = 3" style="position:fixed">겹치기</div>',
        "",
        "<form action=\"https://evil.example\"><input name=password></form>",
        "",
        "보통 문단 <b onmouseover=\"window.__xss = 4\">굵게</b>",
      ].join("\n"),
    );
    for (const tag of ["script", "iframe", "img", "form", "input", "style", "object", "embed"]) {
      expect(container.querySelector(tag), tag).toBeNull();
    }
    for (const element of Array.from(container.querySelectorAll("*"))) {
      for (const attribute of Array.from(element.attributes)) {
        expect(attribute.name.startsWith("on"), `${element.tagName} ${attribute.name}`).toBe(false);
        expect(attribute.name).not.toBe("style");
      }
    }
    expect((window as unknown as { __xss?: number }).__xss).toBeUndefined();
    expect(container.textContent).toContain("보통 문단");
  });

  it("only links http and https, with a safe rel", () => {
    const { container } = html(
      [
        "[자바스크립트](javascript:alert(1))",
        "[대문자](JaVaScRiPt:alert(1))",
        "[데이터](data:text/html,<script>alert(1)</script>)",
        "[vb](vbscript:msgbox(1))",
        "[상대](/admin/users)",
        "[메일](mailto:someone@example.com)",
        "[정상](https://example.com/report?a=1&b=2)",
        "<javascript:alert(1)>",
        "https://example.org/auto",
      ].join("\n\n"),
    );
    const links = Array.from(container.querySelectorAll("a"));
    expect(links.map((link) => link.getAttribute("href"))).toEqual([
      "https://example.com/report?a=1&b=2",
      "https://example.org/auto",
    ]);
    for (const link of links) {
      expect(link.getAttribute("rel")).toBe("noopener noreferrer nofollow ugc");
      expect(link.getAttribute("target")).toBe("_blank");
    }
    // 링크가 되지 못한 글자는 글자로 남는다.
    expect(container.textContent).toContain("자바스크립트");
    // 실행될 수 있는 자리(속성)에는 어떤 주소도 남지 않는다. 글자로 보이는 것은 괜찮다.
    for (const element of Array.from(container.querySelectorAll("*"))) {
      for (const attribute of Array.from(element.attributes)) {
        expect(attribute.value.toLowerCase()).not.toMatch(/javascript:|vbscript:|data:/);
      }
    }
  });

  it("does not load external images", () => {
    const { container } = html("![추적 픽셀](https://tracker.example/pixel.png)\n\n![](http://x.example/a.gif)");
    expect(container.querySelector("img")).toBeNull();
    expect(container.innerHTML).not.toContain("tracker.example");
    expect(container.textContent).toContain("추적 픽셀");
  });

  it("gives headings only server-style sequential ids and lowers # to h2", () => {
    const markdown = [
      "# 큰 제목",
      "## <script>alert(1)</script>",
      '## <img id="root" name="body">',
      "### 세부",
      "#### 깊은 제목",
      "```",
      "## 코드 안의 줄",
      "```",
      "## root",
    ].join("\n");
    const { container } = html(markdown);
    expect(container.querySelector("h1")).toBeNull();
    const ids = Array.from(container.querySelectorAll("[id]")).map((element) => element.id);
    // 사용자 글자에서 온 id는 없다. 코드 블록 안의 줄은 제목이 아니다.
    expect(ids).toEqual(["sec-1", "sec-2", "sec-3", "sec-4", "sec-5", "sec-6"]);
    expect(container.querySelectorAll("[name]")).toHaveLength(0);
    expect(container.querySelector("#sec-1")?.tagName).toBe("H2");
    expect(container.querySelector("#sec-4")?.tagName).toBe("H3");
    expect(container.querySelector("#sec-6")?.textContent).toBe("root");
    expect(container.querySelector("script")).toBeNull();
  });

  it("renders ordinary Markdown", () => {
    const { container } = html(
      "## 가설\n\n**굵게** _기울임_ `코드`\n\n- 하나\n- 둘\n\n| 항목 | 값 |\n|---|---:|\n| X | 40 |\n\n> 인용\n",
    );
    expect(container.querySelector("strong")?.textContent).toBe("굵게");
    expect(container.querySelectorAll("li")).toHaveLength(2);
    expect(container.querySelector("table td")?.textContent).toBe("X");
    expect(container.querySelector("blockquote")).not.toBeNull();
  });
});

describe("outline", () => {
  // 백엔드 ReportRulesTest와 같은 입력·같은 기대값이다. 규칙을 바꾸면 양쪽을 함께 바꾼다.
  it("matches the server rules", () => {
    const markdown = "# 리포트 안의 큰 제목\n본문\n\n## 투자 목적\n### 세부 가정\n#### 너무 깊은 제목\n## 핵심 가설 ##\n";
    expect(outlineOf(markdown)).toEqual([
      { level: 2, text: "리포트 안의 큰 제목", anchor: "sec-1" },
      { level: 2, text: "투자 목적", anchor: "sec-2" },
      { level: 3, text: "세부 가정", anchor: "sec-3" },
      { level: 2, text: "핵심 가설", anchor: "sec-5" },
    ]);
    expect(
      outlineOf("## 진짜 제목\n```\n## 코드 안의 줄\n```\n~~~\n### 이것도 코드\n~~~\n#제목아님\n    ## 들여쓴 코드\n## 끝\n").map(
        (entry) => entry.text,
      ),
    ).toEqual(["진짜 제목", "끝"]);
    expect(outlineOf(null)).toEqual([]);
    expect(headingLines("a\r\n## 둘째 줄\r## 셋째 줄").map((heading) => heading.line)).toEqual([2, 3]);
  });

  it("estimates reading time at about 500 characters a minute", () => {
    expect(readingMinutes(null)).toBe(1);
    expect(readingMinutes("가".repeat(500))).toBe(1);
    expect(readingMinutes("가".repeat(501))).toBe(2);
    expect(readingMinutes("가".repeat(50_000))).toBe(100);
  });
});
