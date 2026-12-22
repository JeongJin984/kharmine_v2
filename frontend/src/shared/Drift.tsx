import { formatDrift } from "./format";

/**
 * 이탈폭(%p) 표시. 국내 관례대로 초과는 빨강 ▲, 미달은 파랑 ▼ (ui/README 디자인 방향).
 * 색만으로 구분하지 않도록 기호와 부호(+/-)를 함께 쓴다. 기호는 화면 읽기 프로그램에 읽히지 않게 숨긴다.
 */
export function Drift({ value }: { value: string | null | undefined }) {
  const text = formatDrift(value);
  if (text.startsWith("+")) {
    return (
      <span className="up">
        <span aria-hidden="true">▲ </span>
        {text}
      </span>
    );
  }
  if (text.startsWith("-")) {
    return (
      <span className="dn">
        <span aria-hidden="true">▼ </span>
        {text}
      </span>
    );
  }
  return <>{text}</>;
}
