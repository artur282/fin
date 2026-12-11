import { describe, expect, it } from "vitest";

import { clampPercent, progressPercent } from "./progress";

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
