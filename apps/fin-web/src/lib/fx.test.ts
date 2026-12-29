import { describe, expect, it } from "vitest";

import {
  describeAppliedRate,
  formatRateMicros,
  groupRatesByPair,
  parseRateToMicros,
} from "./fx";
import type { FxRate } from "./types";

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

function rate(overrides: Partial<FxRate> = {}): FxRate {
  return {
    id: "fx-1",
    from_currency: "EUR",
    to_currency: "USD",
    rate_date: "2026-12-26",
    rate_micros: 1_080_000,
    source: "manual",
    version: 1,
    created_at: "2026-12-26T00:00:00Z",
    updated_at: "2026-12-26T00:00:00Z",
    ...overrides,
  };
}

describe("FX rate grouping", () => {
  it("groups rates per pair with the newest date first and older dates collapsed", () => {
    const groups = groupRatesByPair([
      rate({ id: "old", rate_date: "2026-12-01", rate_micros: 1_050_000 }),
      rate({ id: "new", rate_date: "2026-12-26" }),
    ]);
    expect(groups).toHaveLength(1);
    expect(groups[0].from_currency).toBe("EUR");
    expect(groups[0].to_currency).toBe("USD");
    expect(groups[0].latest.id).toBe("new");
    expect(groups[0].older.map((row) => row.id)).toEqual(["old"]);
  });

  it("keeps distinct pairs separate, sorted by currency and normalized to uppercase", () => {
    const groups = groupRatesByPair([
      rate({ id: "ves", from_currency: "eur", to_currency: "ves" }),
      rate({ id: "usd", from_currency: "EUR", to_currency: "USD" }),
      rate({ id: "gbp", from_currency: "GBP", to_currency: "EUR" }),
    ]);
    expect(
      groups.map((group) => `${group.from_currency}/${group.to_currency}`),
    ).toEqual(["EUR/USD", "EUR/VES", "GBP/EUR"]);
    expect(groups[0].older).toEqual([]);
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
