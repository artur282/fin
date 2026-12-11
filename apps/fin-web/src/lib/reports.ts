import type { ForecastMonth } from "./types";

const MONTH_NAMES = [
  "January",
  "February",
  "March",
  "April",
  "May",
  "June",
  "July",
  "August",
  "September",
  "October",
  "November",
  "December",
] as const;

const SHORT_MONTH_NAMES = [
  "Jan",
  "Feb",
  "Mar",
  "Apr",
  "May",
  "Jun",
  "Jul",
  "Aug",
  "Sep",
  "Oct",
  "Nov",
  "Dec",
] as const;

const MONTH_KEY = /^(\d{4})-(\d{2})$/;

/** Current local month in the YYYY-MM form used by month inputs and the API. */
export function currentMonthIso(now: Date = new Date()): string {
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
}

export function isMonthIso(value: string): boolean {
  const match = MONTH_KEY.exec(value);
  if (!match) {
    return false;
  }
  const month = Number(match[2]);
  return month >= 1 && month <= 12;
}

/** Long label for a report month, for example "March 2026". */
export function monthLabel(value: string): string {
  const match = MONTH_KEY.exec(value);
  if (!match || !isMonthIso(value)) {
    return value;
  }
  return `${MONTH_NAMES[Number(match[2]) - 1]} ${match[1]}`;
}

/** Compact chart-axis label, for example "Mar 26". */
export function monthAxisLabel(value: string): string {
  const match = MONTH_KEY.exec(value);
  if (!match || !isMonthIso(value)) {
    return value;
  }
  return `${SHORT_MONTH_NAMES[Number(match[2]) - 1]} ${match[1].slice(2)}`;
}

export interface ForecastChartRow {
  key: string;
  label: string;
  incomeMinor: number;
  expensesMinor: number;
  netMinor: number;
  band: [number, number];
}

/** Shape API forecast months for the Recharts composed chart. */
export function forecastChartRows(months: readonly ForecastMonth[]): ForecastChartRow[] {
  return months.map((month) => ({
    key: month.month,
    label: monthAxisLabel(month.month),
    incomeMinor: month.expected_income_minor,
    expensesMinor: month.expected_expenses_minor,
    netMinor: month.expected_net_minor,
    band: [month.lower_minor, month.upper_minor],
  }));
}
