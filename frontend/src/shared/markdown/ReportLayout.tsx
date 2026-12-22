import { type ReactNode, useEffect, useState } from "react";
import type { OutlineEntry } from "../../api/portfolios";
import { SafeMarkdown } from "./SafeMarkdown";

/**
 * 리포트 읽기 틀: 표지 + 목차(읽는 위치 표시) + 본문. 투자 논리 뷰어·추가 리포트 뷰어·초안 미리보기가 함께 쓴다.
 * 시세·평가는 넣지 않는다(리포트는 발행 시점 문서다).
 */
export function ReportLayout({
  title,
  summary,
  facts,
  outline,
  markdown,
  draftPreview = false,
  beforeBody,
  afterBody,
}: {
  title: string | null;
  summary: string | null;
  /** 표지의 항목들: [이름, 값]. */
  facts: [string, ReactNode][];
  outline: OutlineEntry[];
  markdown: string | null;
  draftPreview?: boolean;
  beforeBody?: ReactNode;
  afterBody?: ReactNode;
}) {
  const active = useActiveSection(outline);
  return (
    <div className="report-layout">
      {outline.length > 0 && (
        <nav className="report-toc" aria-label="목차">
          <p className="report-toc-title">목차</p>
          <ol>
            {outline.map((entry) => (
              <li key={entry.anchor} className={entry.level === 3 ? "toc-sub" : undefined}>
                <a href={`#${entry.anchor}`} aria-current={active === entry.anchor ? "location" : undefined}>
                  {entry.text}
                </a>
              </li>
            ))}
          </ol>
        </nav>
      )}
      <article className="report-article">
        {draftPreview && (
          <p className="form-info" role="status">
            초안 미리보기 — 발행되지 않음
          </p>
        )}
        <header className="report-cover">
          <h1>{title && title.trim() !== "" ? title : "(제목 없음)"}</h1>
          {summary && <p className="report-summary">{summary}</p>}
          <dl className="report-facts">
            {facts.map(([name, value]) => (
              <div key={name}>
                <dt>{name}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
        </header>
        {beforeBody}
        <SafeMarkdown markdown={markdown} />
        {afterBody}
      </article>
    </div>
  );
}

/** 화면 위쪽에 가장 가까이 지나간 제목을 지금 읽는 위치로 본다. */
function useActiveSection(outline: OutlineEntry[]): string | null {
  const [active, setActive] = useState<string | null>(null);
  const anchors = outline.map((entry) => entry.anchor).join(",");
  useEffect(() => {
    if (anchors === "" || typeof IntersectionObserver === "undefined") {
      return;
    }
    const elements = anchors
      .split(",")
      .map((anchor) => document.getElementById(anchor))
      .filter((element): element is HTMLElement => element !== null);
    const visible = new Set<string>();
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            visible.add(entry.target.id);
          } else {
            visible.delete(entry.target.id);
          }
        }
        const first = elements.find((element) => visible.has(element.id));
        if (first) {
          setActive(first.id);
        }
      },
      { rootMargin: "0px 0px -70% 0px" },
    );
    elements.forEach((element) => observer.observe(element));
    return () => observer.disconnect();
  }, [anchors]);
  return active;
}
