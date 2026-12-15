/**
 * FX rate parsing and display helpers.
 *
 * A rate crosses the API as integer micros: 1 from_currency =
 * rate_micros / 1_000_000 to_currency. Decimal input is parsed with integer
 * string math and no floating point, matching the server's integer contract.
 */

import type { AppliedFxRate } from "./types";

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

/** One human-readable line for an FX rate applied by a report or forecast. */
export function describeAppliedRate(rate: AppliedFxRate): string {
  const direction = `${rate.from_currency} → ${rate.to_currency}`;
  const reciprocal = rate.reciprocal ? " (reciprocal)" : "";
  return `${direction} at ${formatRateMicros(rate.rate_micros)} on ${rate.rate_date}${reciprocal}`;
}
