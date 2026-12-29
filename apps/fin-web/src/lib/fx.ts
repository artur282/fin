/**
 * FX rate parsing and display helpers.
 *
 * A rate crosses the API as integer micros: 1 from_currency =
 * rate_micros / 1_000_000 to_currency. Decimal input is parsed with integer
 * string math and no floating point, matching the server's integer contract.
 */

import { normalizeCurrency } from "./money";
import type { AppliedFxRate, FxRate } from "./types";

export const RATE_MICROS_SCALE = 1_000_000;

const RATE_PATTERN = /^(\d+)(?:\.(\d{1,6}))?$/;
const MAX_SAFE = BigInt(Number.MAX_SAFE_INTEGER);

/**
 * Parse a positive decimal rate such as "1.08" into integer micros.
 *
 * More than six decimal places cannot be represented exactly, so the input is
 * rejected instead of being silently rounded.
 */
export function parseRateToMicros(input: string): number {
  const trimmed = input.trim().replace(/\u00a0/g, "").replace(/\s/g, "");
  if (trimmed === "") {
    throw new Error("Rate is required");
  }
  const match = RATE_PATTERN.exec(trimmed);
  if (!match) {
    throw new Error("Rate must be a positive decimal with at most 6 decimal places");
  }
  const [, wholePart, fractionPart = ""] = match;
  const micros =
    BigInt(wholePart) * BigInt(RATE_MICROS_SCALE) +
    BigInt(fractionPart.padEnd(6, "0"));
  if (micros <= 0n) {
    throw new Error("Rate must be greater than zero");
  }
  if (micros > MAX_SAFE) {
    throw new Error("Rate is too large");
  }
  return Number(micros);
}

/** Render integer micros as a plain decimal without trailing zeros. */
export function formatRateMicros(rateMicros: number): string {
  if (!Number.isSafeInteger(rateMicros) || rateMicros < 0) {
    throw new Error("rate_micros must be a non-negative integer");
  }
  const micros = BigInt(rateMicros);
  const scale = BigInt(RATE_MICROS_SCALE);
  const whole = micros / scale;
  const fraction = String(micros % scale).padStart(6, "0").replace(/0+$/, "");
  return fraction === "" ? String(whole) : `${whole}.${fraction}`;
}

export interface FxRateGroup {
  from_currency: string;
  to_currency: string;
  latest: FxRate;
  older: FxRate[];
}

/**
 * Group rates per currency pair, newest date first, so the card shows the
 * current rate for each pair and collapses older dates under it.
 */
export function groupRatesByPair(rates: readonly FxRate[]): FxRateGroup[] {
  const groups = new Map<string, { from: string; to: string; rows: FxRate[] }>();
  for (const rate of rates) {
    const from = normalizeCurrency(rate.from_currency);
    const to = normalizeCurrency(rate.to_currency);
    const key = `${from}\u0000${to}`;
    const group = groups.get(key) ?? { from, to, rows: [] };
    group.rows.push(rate);
    groups.set(key, group);
  }
  return [...groups.values()]
    .map(({ from, to, rows }) => {
      const sorted = [...rows].sort((left, right) => {
        if (left.rate_date !== right.rate_date) {
          return left.rate_date < right.rate_date ? 1 : -1;
        }
        return left.id < right.id ? 1 : left.id > right.id ? -1 : 0;
      });
      return {
        from_currency: from,
        to_currency: to,
        latest: sorted[0],
        older: sorted.slice(1),
      };
    })
    .sort((left, right) => {
      if (left.from_currency !== right.from_currency) {
        return left.from_currency < right.from_currency ? -1 : 1;
      }
      if (left.to_currency !== right.to_currency) {
        return left.to_currency < right.to_currency ? -1 : 1;
      }
      return 0;
    });
}

/** One human-readable line for an FX rate applied by a report or forecast. */
export function describeAppliedRate(rate: AppliedFxRate): string {
  const direction = `${rate.from_currency} → ${rate.to_currency}`;
  const reciprocal = rate.reciprocal ? " (reciprocal)" : "";
  return `${direction} at ${formatRateMicros(rate.rate_micros)} on ${rate.rate_date}${reciprocal}`;
}
