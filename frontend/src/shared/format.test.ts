import { describe, expect, it } from "vitest";
import { formatDecimal, formatKrw } from "./format";

describe("formatDecimal", () => {
  it("groups thousands and drops trailing zeros without converting to a floating-point number", () => {
    expect(formatDecimal("10000000.0000000000")).toBe("10,000,000");
    expect(formatDecimal("0.5000000000")).toBe("0.5");
    // 10자리까지만 보여 주고(잘라 냄) 끝의 0은 지운다.
    expect(formatDecimal("1400.123456789012")).toBe("1,400.123456789");
    // 부동소수점으로는 정확히 표현되지 않는 큰 값도 글자 그대로 나온다.
    expect(formatDecimal("123456789012345678.0000000001")).toBe("123,456,789,012,345,678.0000000001");
    expect(formatDecimal("-2000.0000000000")).toBe("-2,000");
    expect(formatDecimal("-0.0000000000")).toBe("0");
  });

  it("shows a dash for a missing value instead of zero", () => {
    expect(formatDecimal(null)).toBe("–");
    expect(formatDecimal(undefined)).toBe("–");
    expect(formatKrw(null)).toBe("–");
    expect(formatKrw("0.0000000000")).toBe("0원");
    expect(formatKrw("4500000.0000000000")).toBe("4,500,000원");
  });
});
