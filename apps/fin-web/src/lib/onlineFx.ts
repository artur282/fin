/**
 * Online exchange rates from open.er-api.com (free, no API key, CORS-enabled).
 *
 * Rates cross the app as integer micros: 1 base = rate_micros / 1_000_000 to.
 * The provider returns decimal numbers, so each one is rounded to the nearest
 * micro once here and nothing else in the UI uses floating point.
 */

import { formatRateMicros } from "./fx";
import { isValidCurrencyCode, normalizeCurrency } from "./money";

export const ONLINE_FX_SOURCE = "open.er-api.com";
export const ONLINE_FX_ENDPOINT = "https://open.er-api.com/v6/latest/";

export const INVALID_ONLINE_CURRENCY_MESSAGE =
  "Currency must be a 3-10 character uppercase code.";
export const SAME_ONLINE_CURRENCY_MESSAGE = "From and to currencies must differ.";
export const ONLINE_FX_NETWORK_ERROR =
  "Could not reach the online rate service. Check your connection and try again.";
export const ONLINE_FX_MALFORMED_ERROR =
  "The online rate service returned an invalid response.";
export const ONLINE_FX_UNAVAILABLE_ERROR =
  "The online rate service is unavailable. Try again later.";

/** One latest-rates snapshot: 1 base = ratesMicros[to] / 1_000_000. */
export interface OnlineFxQuote {
  base: string;
  rateDate: string;
  source: string;
  ratesMicros: Record<string, number>;
}

/** A user-facing failure from the online rate service. */
export class OnlineFxError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "OnlineFxError";
  }
}

export type OnlineFxFetch = typeof fetch;

function utcDate(value: Date): string {
  return value.toISOString().slice(0, 10);
}

/** Parses `time_last_update_utc` into a YYYY-MM-DD UTC date. */
function parseRateDate(raw: unknown, now: Date): string {
  if (typeof raw === "string" && raw.trim() !== "") {
    const timestamp = Date.parse(raw);
    if (Number.isFinite(timestamp)) {
      return utcDate(new Date(timestamp));
    }
  }
  return utcDate(now);
}

function toMicros(value: unknown): number | null {
  if (typeof value !== "number" || !Number.isFinite(value) || value <= 0) {
    return null;
  }
  const micros = Math.round(value * 1_000_000);
  if (!Number.isSafeInteger(micros) || micros <= 0) {
    return null;
  }
  return micros;
}

function requireBase(base: string): string {
  const normalized = normalizeCurrency(base);
  if (!isValidCurrencyCode(normalized)) {
    throw new OnlineFxError(INVALID_ONLINE_CURRENCY_MESSAGE);
  }
  return normalized;
}

/** Validates the provider payload and converts its rates to integer micros. */
export function parseOnlineFxResponse(
  payload: unknown,
  base: string,
  now: Date = new Date(),
): OnlineFxQuote {
  const expectedBase = requireBase(base);
  if (typeof payload !== "object" || payload === null || Array.isArray(payload)) {
    throw new OnlineFxError(ONLINE_FX_MALFORMED_ERROR);
  }
  const record = payload as Record<string, unknown>;
  if (record.result !== "success") {
    const errorType =
      typeof record["error-type"] === "string" ? record["error-type"] : "unsupported";
    throw new OnlineFxError(
      `No online rates are available for ${expectedBase} (${errorType}).`,
    );
  }
  const baseCode =
    typeof record.base_code === "string" ? normalizeCurrency(record.base_code) : "";
  if (baseCode !== expectedBase) {
    throw new OnlineFxError(ONLINE_FX_MALFORMED_ERROR);
  }
  const rawRates = record.rates;
  if (typeof rawRates !== "object" || rawRates === null || Array.isArray(rawRates)) {
    throw new OnlineFxError(ONLINE_FX_MALFORMED_ERROR);
  }
  const ratesMicros: Record<string, number> = {};
  for (const [code, value] of Object.entries(rawRates as Record<string, unknown>)) {
    const currency = normalizeCurrency(code);
    if (!isValidCurrencyCode(currency)) {
      continue;
    }
    const micros = toMicros(value);
    if (micros !== null) {
      ratesMicros[currency] = micros;
    }
  }
  if (Object.keys(ratesMicros).length === 0) {
    throw new OnlineFxError(ONLINE_FX_MALFORMED_ERROR);
  }
  return {
    base: expectedBase,
    rateDate: parseRateDate(record.time_last_update_utc, now),
    source: ONLINE_FX_SOURCE,
    ratesMicros,
  };
}

/** Fetches the latest rates for one base currency. */
export async function fetchOnlineFxRates(
  base: string,
  fetchImpl: OnlineFxFetch = fetch,
): Promise<OnlineFxQuote> {
  const expectedBase = requireBase(base);
  let response: Response;
  try {
    response = await fetchImpl(
      `${ONLINE_FX_ENDPOINT}${encodeURIComponent(expectedBase)}`,
      { method: "GET", headers: { Accept: "application/json" } },
    );
  } catch {
    throw new OnlineFxError(ONLINE_FX_NETWORK_ERROR);
  }
  if (response.status === 404) {
    throw new OnlineFxError(`No online rates are available for ${expectedBase}.`);
  }
  if (!response.ok) {
    throw new OnlineFxError(ONLINE_FX_UNAVAILABLE_ERROR);
  }
  let payload: unknown;
  try {
    payload = await response.json();
  } catch {
    throw new OnlineFxError(ONLINE_FX_MALFORMED_ERROR);
  }
  return parseOnlineFxResponse(payload, expectedBase);
}

/** Returns the micros rate for one pair from a quote. */
export function onlineRateMicros(quote: OnlineFxQuote, to: string): number {
  const target = requireBase(to);
  if (target === quote.base) {
    throw new OnlineFxError(SAME_ONLINE_CURRENCY_MESSAGE);
  }
  const micros = quote.ratesMicros[target];
  if (micros === undefined) {
    throw new OnlineFxError(
      `No online rate is available for ${quote.base} → ${target}.`,
    );
  }
  return micros;
}

/** Decimal form for the Rate input. */
export function onlineRateInput(quote: OnlineFxQuote, to: string): string {
  return formatRateMicros(onlineRateMicros(quote, to));
}
