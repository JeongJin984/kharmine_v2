import { useQuery } from "@tanstack/react-query";
import { type KeyboardEvent, useState } from "react";
import { listTags } from "../../api/reports";

export const MAX_TAGS_PER_REPORT = 10;

/** 서버와 같은 기준으로 같은 태그인지 본다: 공백 정리 + NFC + 소문자. 최종 판정은 서버가 한다. */
function normalized(name: string): string {
  return name.normalize("NFC").replace(/\s+/g, " ").trim().toLowerCase();
}

/**
 * 태그 칩 입력 + 자동 완성(사용 횟수순). 없는 이름은 저장할 때 새 태그가 된다.
 * 리포트당 10개, 이름 1~30자, `#`·쉼표·줄바꿈 금지.
 */
export function TagInput({
  value,
  onChange,
  suggestion,
}: {
  value: string[];
  onChange: (tags: string[]) => void;
  /** 템플릿 이름과 같은 태그 제안. 눌러야 붙는다. */
  suggestion?: string | null;
}) {
  const [text, setText] = useState("");
  const [error, setError] = useState<string | null>(null);
  const suggestions = useQuery({
    queryKey: ["report-tags", "suggest", text.trim()],
    queryFn: () => listTags(text.trim()),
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
    if (value.length >= MAX_TAGS_PER_REPORT) {
      setError(`태그는 리포트마다 ${MAX_TAGS_PER_REPORT}개까지 붙일 수 있습니다.`);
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
  const showSuggestion = suggestion && !value.some((name) => normalized(name) === normalized(suggestion));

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
        태그 ({value.length}/{MAX_TAGS_PER_REPORT})
        <input
          value={text}
          placeholder="입력 후 Enter"
          onChange={(event) => setText(event.target.value)}
          onKeyDown={onKeyDown}
          onBlur={() => add(text)}
        />
      </label>
      {showSuggestion && (
        <button type="button" className="link" onClick={() => add(suggestion)}>
          #{suggestion} 태그 붙이기
        </button>
      )}
      {offered.length > 0 && (
        <ul className="choices" aria-label="기존 태그">
          {offered.slice(0, 8).map((tag) => (
            <li key={tag.tagId}>
              {/* onBlur보다 먼저 처리되도록 mousedown에서 고른다. */}
              <button type="button" className="link" onMouseDown={(event) => { event.preventDefault(); add(tag.name); }}>
                #{tag.name} <span className="muted">{tag.reportCount ?? 0}</span>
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
