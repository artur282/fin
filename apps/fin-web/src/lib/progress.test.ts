import { describe, expect, it } from "vitest";

import { clampPercent, monthsUntil, progressPercent, requiredMonthlyMinor } from "./progress";

describe("clampPercent", () => {
  it("clamps a percent to the 0-100 bar range", () => {
    expect(clampPercent(-5)).toBe(0);
    expect(clampPercent(42)).toBe(42);
    expect(clampPercent(180)).toBe(100);
  });

  it("treats non-finite input as zero", () => {
    expect(clampPercent(Number.NaN)).toBe(0);
    expect(clampPercent(Number.POSITIVE_INFINITY)).toBe(0);
  });
});

describe("progressPercent", () => {
  it("rounds the share of a positive target", () => {
    expect(progressPercent(5000, 20000)).toBe(25);
    expect(progressPercent(333, 1000)).toBe(33);
  });

  it("caps over-achievement and floors negative progress", () => {
    expect(progressPercent(25000, 20000)).toBe(100);
    expect(progressPercent(-100, 20000)).toBe(0);
  });

  it("returns zero when the target is not positive", () => {
    expect(progressPercent(1000, 0)).toBe(0);
    expect(progressPercent(1000, -5)).toBe(0);
    expect(progressPercent(Number.NaN, 100)).toBe(0);
  });
});

describe("monthsUntil", () => {
  const today = new Date("2026-12-11T00:00:00");

  it("counts a partial month as one", () => {
    expect(monthsUntil("2027-12-01", today)).toBe(12);
    expect(monthsUntil("2027-12-31", today)).toBe(13);
  });

  it("returns zero for past dates and invalid input", () => {
    expect(monthsUntil("2026-11-30", today)).toBe(0);
    expect(monthsUntil("not-a-date", today)).toBe(0);
  });
});

describe("requiredMonthlyMinor", () => {
  const today = new Date("2026-12-11T00:00:00");

  it("splits the remaining target over the months left", () => {
    expect(requiredMonthlyMinor(0, 120000, "2027-12-01", today)).toBe(10000);
    expect(requiredMonthlyMinor(60000, 120000, "2027-12-01", today)).toBe(5000);
  });

  it("returns zero when reached, due or invalid", () => {
    expect(requiredMonthlyMinor(120000, 120000, "2027-12-01", today)).toBe(0);
    expect(requiredMonthlyMinor(50000, 120000, "2026-01-01", today)).toBe(0);
    expect(requiredMonthlyMinor(0, 0, "2027-12-01", today)).toBe(0);
  });
});
