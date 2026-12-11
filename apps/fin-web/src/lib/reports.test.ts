import { describe, expect, it } from "vitest";

import {
  currentMonthIso,
  forecastChartRows,
  isMonthIso,
  monthAxisLabel,
  monthLabel,
} from "./reports";
import type { ForecastMonth } from "./types";

describe("currentMonthIso", () => {
  it("formats the local month as YYYY-MM", () => {
    expect(currentMonthIso(new Date(2026, 0, 15))).toBe("2026-01");
    expect(currentMonthIso(new Date(2026, 11, 1))).toBe("2026-12");
  });
});

describe("isMonthIso", () => {
  it("accepts real calendar months only", () => {
    expect(isMonthIso("2026-03")).toBe(true);
    expect(isMonthIso("2026-13")).toBe(false);
    expect(isMonthIso("2026-3")).toBe(false);
    expect(isMonthIso("March 2026")).toBe(false);
  });
});

describe("month labels", () => {
  it("renders long and compact labels", () => {
    expect(monthLabel("2026-01")).toBe("January 2026");
    expect(monthAxisLabel("2026-12")).toBe("Dec 26");
  });

  it("returns the raw value when the month is invalid", () => {
    expect(monthLabel("not-a-month")).toBe("not-a-month");
    expect(monthAxisLabel("2026-13")).toBe("2026-13");
  });
});

describe("forecastChartRows", () => {
  it("maps API months to chart rows with a lower/upper band", () => {
    const months: ForecastMonth[] = [
      {
        month: "2026-12",
        expected_income_minor: 300000,
        expected_expenses_minor: 210000,
        expected_net_minor: 90000,
        lower_minor: 250000,
        upper_minor: 320000,
        renewals: [],
      },
    ];

    expect(forecastChartRows(months)).toEqual([
      {
        key: "2026-12",
        label: "Dec 26",
        incomeMinor: 300000,
        expensesMinor: 210000,
        netMinor: 90000,
        band: [250000, 320000],
      },
    ]);
  });
});
