import { type ComponentPropsWithoutRef, type ReactNode, useMemo } from "react";
import Markdown, { type Components, type ExtraProps } from "react-markdown";
import rehypeSanitize, { defaultSchema } from "rehype-sanitize";
import remarkGfm from "remark-gfm";
import { headingLines } from "./outline";

/**
 * 안전한 Markdown 렌더러 (SPEC 8장, ARCH 10장). 투자 논리·추가 리포트·초안 미리보기·점검 기록이 모두 이것을 쓴다.
 *
 * - 원시 HTML은 해석하지 않는다(HTML로 넣지 않는다). `dangerouslySetInnerHTML`을 쓰지 않는다.
 * - 허용 목록에 있는 요소·속성만 남긴다. script·iframe·이벤트 핸들러·style은 없다.
 * - 링크는 http/https만, 새 창 + 안전한 rel. `javascript:` 등은 링크가 되지 않는다.
 * - 외부 이미지는 불러오지 않는다(대체 글자만 보여 준다).
 * - 제목 id는 서버와 같은 규칙의 `sec-N`만 쓴다. 사용자 글자로 id를 만들지 않는다(DOM clobbering 방지).
 */

// 기본 허용 목록에서 더 줄인다: id·name·class 같은 식별 속성과 입력 요소를 빼고, 링크 프로토콜을 http/https로 제한한다.
const schema = {
  ...defaultSchema,
  tagNames: (defaultSchema.tagNames ?? []).filter((tag) => !["input", "details", "summary", "picture", "source"].includes(tag)),
  attributes: {
    a: ["href"],
    img: ["alt"],
    th: ["align"],
    td: ["align"],
    ol: ["start"],
    code: [["className", /^language-[\w-]+$/]],
  },
  protocols: { href: ["http", "https"] },
  clobberPrefix: "md-",
  strip: ["script", "style"],
};

function safeUrl(url: string): string {
  return /^https?:\/\//i.test(url.trim()) ? url : "";
}

type HeadingTag = "h2" | "h3" | "h4" | "h5" | "h6";

export function SafeMarkdown({ markdown }: { markdown: string | null | undefined }) {
  const source = markdown ?? "";
  const components = useMemo<Components>(() => {
    const anchorByLine = new Map(headingLines(source).map((heading) => [heading.line, heading.anchor]));
    const heading =
      (tag: HeadingTag) =>
      ({ node, children }: ComponentPropsWithoutRef<"h2"> & ExtraProps): ReactNode => {
        const Tag = tag;
        const line = node?.position?.start.line;
        const id = line === undefined ? undefined : anchorByLine.get(line);
        return (
          <Tag id={id} tabIndex={id ? -1 : undefined}>
            {children}
          </Tag>
        );
      };
    return {
      // '#'은 리포트 제목 전용이다. 본문에서는 2단계로 낮춘다.
      h1: heading("h2"),
      h2: heading("h2"),
      h3: heading("h3"),
      h4: heading("h4"),
      h5: heading("h5"),
      h6: heading("h6"),
      a: ({ href, children }) =>
        href ? (
          <a href={href} target="_blank" rel="noopener noreferrer nofollow ugc">
            {children}
          </a>
        ) : (
          // 허용되지 않는 주소는 링크로 만들지 않는다.
          <span>{children}</span>
        ),
      // 외부 이미지는 불러오지 않는다.
      img: ({ alt }) => <span className="md-image-disabled">[이미지{alt ? `: ${alt}` : ""} — 표시하지 않음]</span>,
      table: ({ children }) => (
        <div className="table-scroll">
          <table>{children}</table>
        </div>
      ),
    };
  }, [source]);

  return (
    <div className="markdown-body">
      <Markdown
        remarkPlugins={[remarkGfm]}
        rehypePlugins={[[rehypeSanitize, schema]]}
        urlTransform={safeUrl}
        components={components}
      >
        {source}
      </Markdown>
    </div>
  );
}
