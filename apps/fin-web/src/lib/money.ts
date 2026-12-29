/**
 * Money helpers for the Fin web client.
 *
 * Amounts cross the API as integer minor units plus an ISO-4217 currency.
 * Nothing here uses floating point for arithmetic: decimal input is parsed
 * with string math and rounded half away from zero.
 */

export const DEFAULT_CURRENCY = "EUR";

const ZERO_DECIMAL_CURRENCIES = new Set([
  "BIF",
  "CLP",
  "DJF",
  "GNF",
  "ISK",
  "JPY",
  "KMF",
  "KRW",
  "PYG",
  "RWF",
  "UGX",
  "UYI",
  "VND",
  "VUV",
  "XAF",
  "XOF",
  "XPF",
]);

const THREE_DECIMAL_CURRENCIES = new Set(["BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND"]);

const AMOUNT_PATTERN = /^([+-]?)(\d+)(?:\.(\d+))?$/;
const MAX_SAFE = BigInt(Number.MAX_SAFE_INTEGER);

export function normalizeCurrency(currency: string): string {
  return currency.trim().toUpperCase();
}

export function isValidCurrencyCode(currency: string): boolean {
  return /^[A-Z0-9]{3,10}$/.test(normalizeCurrency(currency));
}

/** Number of decimal digits used by a currency per ISO-4217. */
export function minorUnitDigits(currency: string): number {
  const code = normalizeCurrency(currency);
  if (!/^[A-Z0-9]{3,10}$/.test(code)) {
    throw new Error("currency must be a 3-10 character uppercase code");
  }
  if (ZERO_DECIMAL_CURRENCIES.has(code)) {
    return 0;
  }
  if (THREE_DECIMAL_CURRENCIES.has(code)) {
    return 3;
  }
  return 2;
}

/**
 * Parse a decimal string such as "12.34" or "-0.005" into integer minor units.
 *
 * The value is rounded half away from zero at the currency precision, so
 * "1.005" EUR becomes 101 minor units (one cent) without float drift.
 */
export function parseAmountToMinor(input: string, currency: string = DEFAULT_CURRENCY): number {
  const trimmed = input.trim().replace(/\u00a0/g, "").replace(/\s/g, "");
  if (trimmed === "") {
    throw new Error("Amount is required");
  }

  const match = AMOUNT_PATTERN.exec(trimmed);
  if (!match) {
    throw new Error("Amount must be a number such as 12.34");
  }

  const [, signPart, wholePart = "0", fractionPart = ""] = match;
  const sign = signPart === "-" ? -1n : 1n;
  const digits = minorUnitDigits(currency);
  const scale = 10n ** BigInt(digits);

  let minor = BigInt(wholePart) * scale;
  if (digits === 0) {
    const firstFractionDigit = fractionPart.charAt(0);
    if (firstFractionDigit !== "" && Number(firstFractionDigit) >= 5) {
      minor += 1n;
    }
  } else {
    const padded = fractionPart.padEnd(digits + 1, "0");
    minor += BigInt(padded.slice(0, digits));
    if (Number(padded.charAt(digits)) >= 5) {
      minor += 1n;
    }
  }

  const signed = sign * minor;
  if (signed > MAX_SAFE || signed < -MAX_SAFE) {
    throw new Error("Amount is too large");
  }
  return Number(signed);
}

/**
 * Render integer minor units as a plain decimal string (no symbol, no grouping).
 * This is the inverse of parseAmountToMinor, useful for inputs and exports.
 */
export function minorToDecimalString(amountMinor: number, currency: string): string {
  if (!Number.isSafeInteger(amountMinor)) {
    throw new Error("amount must be an integer number of minor units");
  }
  const digits = minorUnitDigits(currency);
  const sign = amountMinor < 0 ? "-" : "";
  const absolute = Math.abs(amountMinor);
  if (digits === 0) {
    return `${sign}${absolute}`;
  }
  const scale = 10 ** digits;
  const whole = Math.floor(absolute / scale);
  const fraction = String(absolute % scale).padStart(digits, "0");
  return `${sign}${whole}.${fraction}`;
}

/** Format integer minor units as a localized currency string. */
export function formatMinor(
  amountMinor: number,
  currency: string,
  locale: string = "en-US",
): string {
  if (!Number.isSafeInteger(amountMinor)) {
    throw new Error("amount must be an integer number of minor units");
  }
  const code = normalizeCurrency(currency);
  const digits = minorUnitDigits(code);
  const major = amountMinor / 10 ** digits;
  if (code.length === 3) {
    try {
      return new Intl.NumberFormat(locale, {
        style: "currency",
        currency: code,
        minimumFractionDigits: digits,
        maximumFractionDigits: digits,
      }).format(major);
    } catch {
      // Unknown 3-letter codes fall through to the grouped code formatter.
    }
  }
  // Wide currency codes (USDC, USDT, TOKEN…) are not valid ISO 4217 codes for
  // Intl; keep the grouped major-unit + code shape the API formats.
  const negative = amountMinor < 0;
  const magnitude = BigInt(Math.abs(amountMinor));
  const scale = 10n ** BigInt(digits);
  const whole = magnitude / scale;
  const fraction = magnitude % scale;
  const grouped = whole.toString().replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  const decimal = digits > 0 ? `.${fraction.toString().padStart(digits, "0")}` : "";
  return `${negative ? "-" : ""}${grouped}${decimal} ${code}`;
}

/** Derive an account balance: opening balance plus every transaction amount. */
export function computeBalance(
  openingBalanceMinor: number,
  amountsMinor: Iterable<number>,
): number {
  let total = openingBalanceMinor;
  for (const amount of amountsMinor) {
    total += amount;
  }
  return total;
}

export function sumMinor(values: Iterable<number>): number {
  let total = 0;
  for (const value of values) {
    total += value;
  }
  return total;
}

export interface CashflowTransaction {
  date: string;
  amount_minor: number;
  currency: string;
  /** Linked transfer legs are balance moves, not cashflow. */
  transfer_id?: string | null;
}

export interface MonthBucket {
  /** Calendar month in YYYY-MM form. */
  key: string;
  /** Short English month label, for example "Jul". */
  label: string;
  netMinor: number;
}

export interface CashflowOptions {
  months?: number;
  now?: Date;
  /** When set, only transactions in this currency are counted. */
  currency?: string;
}

const MONTH_LABEL = new Intl.DateTimeFormat("en-US", { month: "short", timeZone: "UTC" });

/**
 * Aggregate real transactions into ordered month buckets, oldest first.
 * Dates outside the window and malformed dates are ignored; no data is invented.
 */
export function monthlyCashflow(
  transactions: readonly CashflowTransaction[],
  options: CashflowOptions = {},
): MonthBucket[] {
  const months = options.months ?? 6;
  if (!Number.isInteger(months) || months < 1 || months > 36) {
    throw new Error("months must be an integer between 1 and 36");
  }
  const now = options.now ?? new Date();
  const currency = options.currency ? normalizeCurrency(options.currency) : undefined;

  const buckets = new Map<string, MonthBucket>();
  for (let offset = months - 1; offset >= 0; offset -= 1) {
    const date = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() - offset, 1));
    const key = `${date.getUTCFullYear()}-${String(date.getUTCMonth() + 1).padStart(2, "0")}`;
    buckets.set(key, { key, label: MONTH_LABEL.format(date), netMinor: 0 });
  }

  for (const transaction of transactions) {
    if (transaction.transfer_id) {
      continue;
    }
    if (currency !== undefined && normalizeCurrency(transaction.currency) !== currency) {
      continue;
    }
    const key = transaction.date.slice(0, 7);
    const bucket = buckets.get(key);
    if (bucket === undefined) {
      continue;
    }
    bucket.netMinor += transaction.amount_minor;
  }

  return [...buckets.values()];
}
