import { describe, expect, it } from "vitest";

import { describeAppliedRate, formatRateMicros, parseRateToMicros } from "./fx";

describe("FX rate decimal parsing", () => {
  it("parses a decimal rate exactly into integer micros without floats", () => {
    expect(parseRateToMicros("1.08")).toBe(1_080_000);
    expect(parseRateToMicros("0.925")).toBe(925_000);
    expect(parseRateToMicros(" 12.5 ")).toBe(12_500_000);
    expect(parseRateToMicros("1")).toBe(1_000_000);
    expect(parseRateToMicros("0.000001")).toBe(1);
    expect(parseRateToMicros("0001.080000")).toBe(1_080_000);
    expect(parseRateToMicros("1234.567890")).toBe(1_234_567_890);
  });

  it("rejects empty, malformed, zero, negative or too-precise rates", () => {
    expect(() => parseRateToMicros("")).toThrow("Rate is required");
    expect(() => parseRateToMicros("   ")).toThrow("Rate is required");
    for (const value of [
      "abc",
      "1,08",
      "-1",
      "+1",
      "1.2345678",
      ".5",
      "1.",
      "1e3",
    ]) {
      expect(() => parseRateToMicros(value)).toThrow(
        "Rate must be a positive decimal with at most 6 decimal places",
      );
    }
    expect(() => parseRateToMicros("0")).toThrow("Rate must be greater than zero");
    expect(() => parseRateToMicros("0.000000")).toThrow("Rate must be greater than zero");
    expect(() => parseRateToMicros("9999999999999")).toThrow("Rate is too large");
  });
});

describe("FX rate formatting", () => {
  it("formats integer micros back to a plain decimal without trailing zeros", () => {
    expect(formatRateMicros(1_080_000)).toBe("1.08");
    expect(formatRateMicros(1_000_000)).toBe("1");
    expect(formatRateMicros(925_000)).toBe("0.925");
    expect(formatRateMicros(1)).toBe("0.000001");
    expect(formatRateMicros(1_234_567_890)).toBe("1234.56789");
  });

  it("describes an applied rate with its stored direction and reciprocal flag", () => {
    expect(
      describeAppliedRate({
        from_currency: "USD",
        to_currency: "EUR",
        rate_date: "2026-12-01",
        rate_micros: 900_000,
        reciprocal: false,
      }),
    ).toBe("USD → EUR at 0.9 on 2026-12-01");
    expect(
      describeAppliedRate({
        from_currency: "EUR",
        to_currency: "GBP",
        rate_date: "2026-12-01",
        rate_micros: 1_250_000,
        reciprocal: true,
      }),
    ).toBe("EUR → GBP at 1.25 on 2026-12-01 (reciprocal)");
  });
});
