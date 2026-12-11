import { describe, expect, it } from "vitest";

import { annualEquivalentMinor, monthlyEquivalentMinor } from "./subscriptions";

describe("subscription equivalents", () => {
  it("keeps monthly amounts and annualizes them", () => {
    expect(monthlyEquivalentMinor(1299, "monthly")).toBe(1299);
    expect(annualEquivalentMinor(1299, "monthly")).toBe(15588);
  });

  it("normalizes weekly, quarterly and yearly cadences", () => {
    expect(monthlyEquivalentMinor(500, "weekly")).toBeCloseTo((500 * 52) / 12);
    expect(annualEquivalentMinor(500, "weekly")).toBe(26000);
    expect(monthlyEquivalentMinor(9000, "quarterly")).toBe(3000);
    expect(annualEquivalentMinor(9000, "quarterly")).toBe(36000);
    expect(monthlyEquivalentMinor(12000, "yearly")).toBe(1000);
    expect(annualEquivalentMinor(12000, "yearly")).toBe(12000);
  });

  it("falls back to the raw amount for unknown cadences", () => {
    expect(monthlyEquivalentMinor(700, "unknown")).toBe(700);
    expect(annualEquivalentMinor(700, "unknown")).toBe(700);
  });
});
