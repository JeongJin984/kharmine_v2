import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { type KeyboardEvent, useId, useState } from "react";

/** 자동 완성에 보일 태그와 그 태그가 붙은 글·리포트 수. */
export interface TagSuggestion {
  name: string;
  count: number;
}

/**
 * 자동 완성되는 태그 검색 입력. 비어 있으면 많이 쓰인 태그를 보여 준다. 위·아래 키와 Enter, 마우스로 고르고 Esc로 닫는다.
 * 고르지 않고 Enter를 누르면 적은 글자 그대로 검색한다(바깥 form이 처리).
 */
export function TagSearch({
  value,
  onChange,
  onPick,
  scope,
  load,
}: {
  value: string;
  onChange: (text: string) => void;
  /** 목록에서 고른 태그. 바로 검색한다. */
  onPick: (name: string) => void;
  /** 태그 출처를 구분하는 캐시 이름. */
  scope: string;
  load: (text: string) => Promise<TagSuggestion[]>;
}) {
  const listId = useId();
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(-1);
  const text = value.trim();
  const suggestions = useQuery({
    queryKey: [scope, "suggest", text],
    queryFn: () => load(text),
    enabled: open,
    placeholderData: keepPreviousData,
    retry: false,
  });
  const items = suggestions.data ?? [];
  const shown = open && items.length > 0;

  const close = () => {
    setOpen(false);
    setActive(-1);
  };
  const pick = (name: string) => {
    close();
    onChange(name);
    onPick(name);
  };
  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.nativeEvent.isComposing) {
      return; // 한글 조합 중의 Enter·방향키는 입력기가 쓴다.
    }
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      setOpen(true);
      if (items.length > 0) {
        const step = event.key === "ArrowDown" ? 1 : -1;
        setActive((current) => (current < 0 && step < 0 ? items.length - 1 : (current + step + items.length) % items.length));
      }
    } else if (event.key === "Enter") {
      const chosen = shown ? items[active] : undefined;
      if (chosen) {
        event.preventDefault();
        pick(chosen.name);
      } else {
        close();
      }
    } else if (event.key === "Escape") {
      close();
    }
  };

  return (
    <span className="inline">
      <input
        role="combobox"
        aria-label="태그 검색"
        aria-autocomplete="list"
        aria-expanded={shown}
        aria-controls={listId}
        aria-activedescendant={shown && active >= 0 ? `${listId}-${active}` : undefined}
        autoComplete="off"
        placeholder="태그"
        maxLength={31}
        value={value}
        onFocus={() => setOpen(true)}
        onBlur={close}
        onChange={(event) => {
          onChange(event.target.value);
          setOpen(true);
          setActive(-1);
        }}
        onKeyDown={onKeyDown}
      />
      {shown && (
        <ul className="choices" role="listbox" id={listId} aria-label="태그 제안">
          {items.map((tag, index) => (
            <li
              key={tag.name}
              id={`${listId}-${index}`}
              role="option"
              aria-selected={index === active}
              // 입력칸이 초점을 잃기 전에 고른다.
              onMouseDown={(event) => {
                event.preventDefault();
                pick(tag.name);
              }}
            >
              #{tag.name} <span className="muted">{tag.count}</span>
            </li>
          ))}
        </ul>
      )}
    </span>
  );
}
