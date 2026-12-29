import { describe, expect, it } from "vitest";

import {
  computeBalance,
  formatMinor,
  minorToDecimalString,
  minorUnitDigits,
  monthlyCashflow,
  parseAmountToMinor,
  sumMinor,
} from "./money";

describe("minorUnitDigits", () => {
  it("uses two decimals for EUR, USD and VES", () => {
    expect(minorUnitDigits("EUR")).toBe(2);
    expect(minorUnitDigits("usd")).toBe(2);
    expect(minorUnitDigits("VES")).toBe(2);
  });

  it("uses zero decimals for JPY and three for KWD", () => {
    expect(minorUnitDigits("JPY")).toBe(0);
    expect(minorUnitDigits("KWD")).toBe(3);
  });

  it("rejects invalid currency codes and defaults wide codes to 2 decimals", () => {
    expect(() => minorUnitDigits("EU")).toThrow(/3-10 character/);
    expect(() => minorUnitDigits("TOOLONGCODE1")).toThrow(/3-10 character/);
    expect(() => minorUnitDigits("EU!")).toThrow(/3-10 character/);
    expect(minorUnitDigits("USDC")).toBe(2);
    expect(minorUnitDigits("USDT")).toBe(2);
  });
});

describe("parseAmountToMinor", () => {
  it("parses whole and decimal amounts into minor units", () => {
    expect(parseAmountToMinor("10", "EUR")).toBe(1000);
    expect(parseAmountToMinor("10.5", "EUR")).toBe(1050);
    expect(parseAmountToMinor("10.50", "EUR")).toBe(1050);
    expect(parseAmountToMinor("0.01", "EUR")).toBe(1);
    expect(parseAmountToMinor(" 12.34 ", "EUR")).toBe(1234);
    expect(parseAmountToMinor("+7.25", "EUR")).toBe(725);
  });

  it("keeps negative amounts negative", () => {
    expect(parseAmountToMinor("-12.34", "EUR")).toBe(-1234);
    expect(parseAmountToMinor("-0.01", "EUR")).toBe(-1);
    expect(parseAmountToMinor("-0.00", "EUR")).toBe(0);
  });

  it("rounds half away from zero at two decimals", () => {
    expect(parseAmountToMinor("1.004", "EUR")).toBe(100);
    expect(parseAmountToMinor("1.005", "EUR")).toBe(101);
    expect(parseAmountToMinor("1.999", "EUR")).toBe(200);
    expect(parseAmountToMinor("-1.004", "EUR")).toBe(-100);
    expect(parseAmountToMinor("-1.005", "EUR")).toBe(-101);
  });

  it("rounds zero-decimal and three-decimal currencies correctly", () => {
    expect(parseAmountToMinor("500", "JPY")).toBe(500);
    expect(parseAmountToMinor("500.4", "JPY")).toBe(500);
    expect(parseAmountToMinor("500.5", "JPY")).toBe(501);
    expect(parseAmountToMinor("1.2345", "KWD")).toBe(1235);
  });

  it("rejects empty, malformed and grouped input", () => {
    expect(() => parseAmountToMinor("", "EUR")).toThrow(/amount/i);
    expect(() => parseAmountToMinor("   ", "EUR")).toThrow(/amount/i);
    expect(() => parseAmountToMinor("abc", "EUR")).toThrow(/number/i);
    expect(() => parseAmountToMinor("1,234.00", "EUR")).toThrow(/number/i);
    expect(() => parseAmountToMinor("1.2.3", "EUR")).toThrow(/number/i);
    expect(() => parseAmountToMinor(".5", "EUR")).toThrow(/number/i);
  });

  it("rejects amounts outside the safe integer range", () => {
    expect(() => parseAmountToMinor("999999999999999999", "EUR")).toThrow(/too large/i);
  });
});

describe("formatMinor", () => {
  it("formats minor units with the account currency", () => {
    expect(formatMinor(123456, "EUR")).toBe("€1,234.56");
    expect(formatMinor(-123456, "EUR")).toBe("-€1,234.56");
    expect(formatMinor(0, "EUR")).toBe("€0.00");
    expect(formatMinor(1234, "USD")).toBe("$12.34");
  });

  it("respects currencies without decimal digits", () => {
    expect(formatMinor(500, "JPY")).toBe("¥500");
  });

  it("formats wide currency codes with grouping and the code", () => {
    expect(formatMinor(150000, "USDC")).toBe("1,500.00 USDC");
    expect(formatMinor(-150000, "usdc")).toBe("-1,500.00 USDC");
    expect(formatMinor(0, "USDC")).toBe("0.00 USDC");
    expect(formatMinor(123456789, "USDT")).toBe("1,234,567.89 USDT");
    expect(formatMinor(123456789, "TOKEN")).toBe("1,234,567.89 TOKEN");
  });

  it("rejects fractional minor units", () => {
    expect(() => formatMinor(12.5, "EUR")).toThrow(/integer/i);
  });
});

describe("minorToDecimalString", () => {
  it("is the inverse of parseAmountToMinor for two-decimal currencies", () => {
    expect(minorToDecimalString(1234, "EUR")).toBe("12.34");
    expect(minorToDecimalString(-1234, "EUR")).toBe("-12.34");
    expect(minorToDecimalString(5, "EUR")).toBe("0.05");
    expect(minorToDecimalString(0, "EUR")).toBe("0.00");
    expect(parseAmountToMinor(minorToDecimalString(-123456, "USD"), "USD")).toBe(-123456);
  });

  it("respects the currency precision", () => {
    expect(minorToDecimalString(500, "JPY")).toBe("500");
    expect(minorToDecimalString(1235, "KWD")).toBe("1.235");
  });

  it("rejects fractional minor units", () => {
    expect(() => minorToDecimalString(12.5, "EUR")).toThrow(/integer/i);
  });
});

describe("computeBalance", () => {
  it("adds opening balance and transaction amounts", () => {
    expect(computeBalance(10000, [-500, -250, 1000])).toBe(10250);
    expect(computeBalance(0, [])).toBe(0);
    expect(computeBalance(-500, [250])).toBe(-250);
  });
});

describe("monthlyCashflow", () => {
  const now = new Date("2026-12-15T12:00:00.000Z");

  it("builds ordered buckets for the last six months", () => {
    const buckets = monthlyCashflow([], { months: 6, now, currency: "EUR" });
    expect(buckets.map((bucket) => bucket.key)).toEqual([
      "2026-07",
      "2026-08",
      "2026-09",
      "2026-10",
      "2026-11",
      "2026-12",
    ]);
    expect(buckets.map((bucket) => bucket.label)).toEqual([
      "Jul",
      "Aug",
      "Sep",
      "Oct",
      "Nov",
      "Dec",
    ]);
    expect(buckets.every((bucket) => bucket.netMinor === 0)).toBe(true);
  });

  it("sums real transactions per month and ignores dates outside the window", () => {
    const buckets = monthlyCashflow(
      [
        { date: "2026-07-01", amount_minor: 100, currency: "EUR" },
        { date: "2026-11-10", amount_minor: -500, currency: "EUR" },
        { date: "2026-12-01", amount_minor: -1000, currency: "EUR" },
        { date: "2026-12-31", amount_minor: 2500, currency: "EUR" },
        { date: "2026-06-30", amount_minor: 999, currency: "EUR" },
        { date: "2027-01-01", amount_minor: 999, currency: "EUR" },
      ],
      { months: 6, now, currency: "EUR" },
    );
    expect(buckets.map((bucket) => bucket.netMinor)).toEqual([100, 0, 0, 0, -500, 1500]);
  });

  it("excludes linked transfer legs from cashflow", () => {
    const buckets = monthlyCashflow(
      [
        { date: "2026-12-03", amount_minor: -1000, currency: "EUR" },
        { date: "2026-12-03", amount_minor: -50000, currency: "EUR", transfer_id: "t-1" },
        { date: "2026-12-03", amount_minor: 50000, currency: "EUR", transfer_id: "t-1" },
      ],
      { months: 1, now, currency: "EUR" },
    );
    expect(buckets[0].netMinor).toBe(-1000);
  });

  it("only counts the requested currency", () => {
    const buckets = monthlyCashflow(
      [
        { date: "2026-12-05", amount_minor: 7777, currency: "USD" },
        { date: "2026-12-06", amount_minor: 100, currency: "EUR" },
      ],
      { months: 1, now, currency: "EUR" },
    );
    expect(buckets).toHaveLength(1);
    expect(buckets[0]?.netMinor).toBe(100);
  });

  it("ignores malformed dates instead of inventing data", () => {
    const buckets = monthlyCashflow(
      [{ date: "not-a-date", amount_minor: 999, currency: "EUR" }],
      { months: 1, now, currency: "EUR" },
    );
    expect(buckets[0]?.netMinor).toBe(0);
  });

  it("rejects an out-of-range number of months", () => {
    expect(() => monthlyCashflow([], { months: 0, now })).toThrow(/months/i);
    expect(() => monthlyCashflow([], { months: 37, now })).toThrow(/months/i);
  });
});

describe("sumMinor", () => {
  it("adds minor unit values", () => {
    expect(sumMinor([100, -50, 0, 25])).toBe(75);
    expect(sumMinor([])).toBe(0);
  });
});
