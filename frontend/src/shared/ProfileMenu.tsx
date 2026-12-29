import { type FocusEvent, type KeyboardEvent, type ReactNode, useEffect, useRef, useState } from "react";
import { useLocation } from "react-router";

/**
 * 상단 오른쪽 프로필 메뉴. 닉네임 버튼을 누르면 열리고, 밖을 누르거나 Esc를 누르거나 다른 화면으로 가면 닫힌다.
 * 안의 항목은 보통의 링크·버튼이라 Tab으로 이동한다.
 */
export function ProfileMenu({ nickname, children }: { nickname: string; children: ReactNode }) {
  const location = useLocation();
  // 연 화면을 기억한다. 화면이 바뀌면 저절로 닫힌 것이 된다.
  const [openedAt, setOpenedAt] = useState<string | null>(null);
  const open = openedAt === location.key;
  const root = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) {
      return;
    }
    const closeOutside = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) {
        setOpenedAt(null);
      }
    };
    document.addEventListener("pointerdown", closeOutside);
    return () => document.removeEventListener("pointerdown", closeOutside);
  }, [open]);

  const onKeyDown = (event: KeyboardEvent) => {
    if (event.key === "Escape" && open) {
      setOpenedAt(null);
      button.current?.focus();
    }
  };
  const onBlur = (event: FocusEvent) => {
    if (event.relatedTarget !== null && !root.current?.contains(event.relatedTarget)) {
      setOpenedAt(null);
    }
  };

  return (
    <div className="profile-menu" ref={root} onKeyDown={onKeyDown} onBlur={onBlur}>
      <button
        type="button"
        ref={button}
        className="profile-button"
        aria-expanded={open}
        aria-controls="profile-menu"
        onClick={() => setOpenedAt(open ? null : location.key)}
      >
        <span className="profile-name">{nickname} 님</span>
        <svg width="12" height="12" viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
          <path d="m2 4 4 4 4-4" />
        </svg>
      </button>
      {open && (
        <nav id="profile-menu" aria-label="프로필 메뉴" className="profile-items">
          {children}
        </nav>
      )}
    </div>
  );
}
