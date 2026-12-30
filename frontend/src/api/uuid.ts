/**
 * 무작위 UUID(v4). `crypto.randomUUID`는 https나 localhost에서만 있다. http로 띄운 스테이징(ADR 0037)에서는 없어서
 * 요청을 보내기도 전에 오류가 난다. 그럴 때는 어디서나 쓸 수 있는 `crypto.getRandomValues`로 같은 형식을 만든다.
 */
export function randomUuid(): string {
  if (typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  const hex = Array.from(bytes, (byte, index) => {
    // 버전 4와 변형 비트를 넣는다.
    const value = index === 6 ? (byte & 0x0f) | 0x40 : index === 8 ? (byte & 0x3f) | 0x80 : byte;
    return value.toString(16).padStart(2, "0");
  }).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
