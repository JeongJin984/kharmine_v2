import { useQuery } from "@tanstack/react-query";
import { type KeyboardEvent, useState } from "react";
import { listTags } from "../../api/reports";
import type { TagSuggestion } from "../../shared/TagSearch";

export const MAX_TAGS = 10;

async function myReportTags(text: string): Promise<TagSuggestion[]> {
  return (await listTags(text)).map((tag) => ({ name: tag.name, count: tag.reportCount ?? 0 }));
}

/** 서버와 같은 기준으로 같은 태그인지 본다: 공백 정리 + NFC + 소문자. 최종 판정은 서버가 한다. */
function normalized(name: string): string {
  return name.normalize("NFC").replace(/\s+/g, " ").trim().toLowerCase();
}

/**
 * 태그 칩 입력 + 자동 완성(사용 횟수순). 없는 이름은 저장할 때 새 태그가 된다.
 * 리포트·커뮤니티 글마다 10개, 이름 1~30자, `#`·쉼표·줄바꿈 금지.
 */
export function TagInput({
  value,
  onChange,
  suggestions: presets = [],
  scope = "report-tags",
  load = myReportTags,
}: {
  value: string[];
  onChange: (tags: string[]) => void;
  /** 미리 권하는 태그(템플릿 이름 등). 눌러야 붙는다. */
  suggestions?: string[];
  /** 자동 완성 출처. 기본은 내 리포트 태그. */
  scope?: string;
  load?: (text: string) => Promise<TagSuggestion[]>;
}) {
  const [text, setText] = useState("");
  const [error, setError] = useState<string | null>(null);
  const suggestions = useQuery({
    queryKey: [scope, "suggest", text.trim()],
    queryFn: () => load(text.trim()),
    enabled: text.trim() !== "",
  });

  const add = (raw: string) => {
    const name = raw.normalize("NFC").replace(/\s+/g, " ").trim();
    if (name === "") {
      return;
    }
    if (/[#,\n\r]/.test(raw) || Array.from(name).length > 30) {
      setError("태그는 1~30자이고 #, 쉼표, 줄바꿈을 쓸 수 없습니다.");
      return;
    }
    if (value.some((tag) => normalized(tag) === normalized(name))) {
      setText("");
      return;
    }
    if (value.length >= MAX_TAGS) {
      setError(`태그는 ${MAX_TAGS}개까지 붙일 수 있습니다.`);
      return;
    }
    setError(null);
    onChange([...value, name]);
    setText("");
  };
  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key === "Enter") {
      event.preventDefault();
      add(text);
    } else if (event.key === "Backspace" && text === "" && value.length > 0) {
      onChange(value.slice(0, -1));
    }
  };
  const offered = (suggestions.data ?? []).filter((tag) => !value.some((name) => normalized(name) === normalized(tag.name)));
  const shownPresets = presets.filter((preset) => !value.some((name) => normalized(name) === normalized(preset)));

  return (
    <div className="tag-input">
      <ul className="chips" aria-label="붙인 태그">
        {value.map((tag) => (
          <li key={tag}>
            #{tag}{" "}
            <button type="button" className="link" aria-label={`${tag} 태그 떼기`} onClick={() => onChange(value.filter((name) => name !== tag))}>
              ×
            </button>
          </li>
        ))}
      </ul>
      <label className="inline">
        태그 ({value.length}/{MAX_TAGS})
        <input
          value={text}
          placeholder="입력 후 Enter"
          onChange={(event) => setText(event.target.value)}
          onKeyDown={onKeyDown}
          onBlur={() => add(text)}
        />
      </label>
      {shownPresets.length > 0 && (
        <span className="actions">
          {shownPresets.map((preset) => (
            <button key={preset} type="button" className="link" onClick={() => add(preset)}>
              #{preset} 태그 붙이기
            </button>
          ))}
        </span>
      )}
      {offered.length > 0 && (
        <ul className="choices" aria-label="기존 태그">
          {offered.slice(0, 8).map((tag) => (
            <li key={tag.name}>
              {/* onBlur보다 먼저 처리되도록 mousedown에서 고른다. */}
              <button type="button" className="link" onMouseDown={(event) => { event.preventDefault(); add(tag.name); }}>
                #{tag.name} <span className="muted">{tag.count}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}
