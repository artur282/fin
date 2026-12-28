const DATE_ONLY = /^(\d{4})-(\d{2})-(\d{2})$/;

import { getUILanguage } from "./i18n";

const DATE_FORMATS: Record<string, Intl.DateTimeFormat> = {
  en: new Intl.DateTimeFormat("en-US", { dateStyle: "medium", timeZone: "UTC" }),
  es: new Intl.DateTimeFormat("es-ES", { dateStyle: "medium", timeZone: "UTC" }),
};

const DATE_TIME_FORMATS: Record<string, Intl.DateTimeFormat> = {
  en: new Intl.DateTimeFormat("en-US", { dateStyle: "medium", timeStyle: "short" }),
  es: new Intl.DateTimeFormat("es-ES", { dateStyle: "medium", timeStyle: "short" }),
};

function pad(value: number): string {
  return String(value).padStart(2, "0");
}

function formatterFor(table: Record<string, Intl.DateTimeFormat>): Intl.DateTimeFormat {
  return table[getUILanguage()] ?? table.en;
}

/** Format an API date (YYYY-MM-DD) without shifting it across time zones. */
export function formatDate(value: string): string {
  const match = DATE_ONLY.exec(value);
  if (!match) {
    return value;
  }
  const [, year, month, day] = match;
  const date = new Date(Date.UTC(Number(year), Number(month) - 1, Number(day)));
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return formatterFor(DATE_FORMATS).format(date);
}

export function formatDateTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return formatterFor(DATE_TIME_FORMATS).format(date);
}

export function todayIsoDate(): string {
  const now = new Date();
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export function monthRangeLabel(buckets: ReadonlyArray<{ key: string; label: string }>): string {
  const first = buckets[0];
  const last = buckets[buckets.length - 1];
  if (!first || !last) {
    return "";
  }
  const firstYear = first.key.slice(0, 4);
  const lastYear = last.key.slice(0, 4);
  return firstYear === lastYear
    ? `${first.label} – ${last.label} ${lastYear}`
    : `${first.label} ${firstYear} – ${last.label} ${lastYear}`;
}
