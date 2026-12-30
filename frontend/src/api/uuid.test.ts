import { afterEach, describe, expect, it, vi } from "vitest";
import { randomUuid } from "./uuid";

const SHAPE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

describe("randomUuid", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("https가 아니라 crypto.randomUUID가 없어도 UUID를 만든다", () => {
    const real = globalThis.crypto;
    vi.stubGlobal("crypto", { getRandomValues: <T extends ArrayBufferView>(array: T) => real.getRandomValues(array as never) as T });
    expect(typeof globalThis.crypto.randomUUID).toBe("undefined");
    const first = randomUuid();
    const second = randomUuid();
    expect(first).toMatch(SHAPE);
    expect(second).not.toBe(first);
  });

  it("crypto.randomUUID가 있으면 그것을 쓴다", () => {
    expect(randomUuid()).toMatch(SHAPE);
  });
});
