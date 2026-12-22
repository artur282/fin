/**
 * Local calculations for a device-only ledger.
 *
 * These functions mirror the server rules in
 * `apps/fin-api/src/fin_api/services/reports.py`,
 * `apps/fin-api/src/fin_api/services/budgets.py` and
 * `apps/fin-api/src/fin_api/services/fx.py` exactly, over the same API
 * shapes the server serializes, so a local profile sees the numbers a server
 * profile would see for the same rows. They are pure: the caller reads the
 * native mirror and passes the rows in.
 *
 * Foreign-currency rows convert at their own date with the latest rate on or
 * before that date: direct pair first, then the reciprocal of the reverse
 * pair. Every conversion uses integer micros and rounds half away from zero
 * without floating point. Rows with no resolvable rate stay excluded and are
 * counted, like the server.
 */

import type {
  Account,
  AccountBalance,
  AppliedFxRate,
  Budget,
  BudgetAlert,
  BudgetStatus,
  Category,
  FxRate,
  MonthlyReport,
  Subscription,
  Transaction,
} from "./types";

/** The live rows the local reader projects from the native mirror. */
export interface LocalLedgerRows {
  fxRates: readonly FxRate[];
  accounts: readonly Account[];
  categories: readonly Category[];
  transactions: readonly Transaction[];
  subscriptions: readonly Subscription[];
  budgets: readonly Budget[];
}

/** 1 from_currency = rate_micros / RATE_SCALE to_currency. */
export const RATE_SCALE = 1_000_000;

const MAX_SAFE = BigInt(Number.MAX_SAFE_INTEGER);
const MIN_SAFE = BigInt(Number.MIN_SAFE_INTEGER);

/** The top lists the report keeps, exactly like the server. */
const TOP_LIMIT = 5;
/** The subscription statuses the report counts. */
const ACTIVE_SUBSCRIPTION_STATUSES = new Set(["detected", "confirmed"]);
/** The month range the API accepts. */
const MONTH_KEY = /^(\d{4})-(\d{2})$/;
const MIN_YEAR = 1900;
const MAX_YEAR = 2100;

/** Divide integers and round halves away from zero, without floats. */
export function divideHalfAway(numerator: bigint, denominator: bigint): bigint {
  if (denominator <= 0n) {
    throw new RangeError("denominator must be positive");
  }
  if (numerator >= 0n) {
    return (numerator + denominator / 2n) / denominator;
  }
  return -((-numerator + denominator / 2n) / denominator);
}

/**
 * Convert minor units using an integer micros rate.
 *
 * Direct: amount_minor * rate_micros / RATE_SCALE.
 * Reciprocal: amount_minor * RATE_SCALE / rate_micros.
 * Both round half away from zero with integer arithmetic only.
 */
export function convertMinor(
  amountMinor: number,
  rateMicros: number,
  reciprocal = false,
): number {
  if (!Number.isSafeInteger(amountMinor)) {
    throw new RangeError("amount must be an integer number of minor units");
  }
  if (!Number.isSafeInteger(rateMicros) || rateMicros <= 0) {
    throw new RangeError("rate_micros must be positive");
  }
  const amount = BigInt(amountMinor);
  const rate = BigInt(rateMicros);
  const result = reciprocal
    ? divideHalfAway(amount * BigInt(RATE_SCALE), rate)
    : divideHalfAway(amount * rate, BigInt(RATE_SCALE));
  if (result > MAX_SAFE || result < MIN_SAFE) {
    throw new RangeError("converted amount is too large");
  }
  return Number(result);
}

interface RateQuote {
  rate_date: string;
  rate_micros: number;
}

function pairKey(fromCurrency: string, toCurrency: string): string {
  return `${fromCurrency}\u0000${toCurrency}`;
}

/** Resolve the latest effective rate for direct and reciprocal pairs. */
export class LocalFxResolver {
  private readonly quotes = new Map<string, RateQuote[]>();

  constructor(rates: readonly FxRate[]) {
    for (const rate of rates) {
      const key = pairKey(rate.from_currency, rate.to_currency);
      const list = this.quotes.get(key) ?? [];
      list.push({ rate_date: rate.rate_date, rate_micros: rate.rate_micros });
      this.quotes.set(key, list);
    }
    for (const list of this.quotes.values()) {
      list.sort((left, right) => compareText(left.rate_date, right.rate_date));
    }
  }

  /** The rate effective on onDate: direct pair first, then reciprocal. */
  resolve(fromCurrency: string, toCurrency: string, onDate: string): AppliedFxRate | null {
    if (fromCurrency === toCurrency) {
      return {
        from_currency: fromCurrency,
        to_currency: toCurrency,
        rate_date: onDate,
        rate_micros: RATE_SCALE,
        reciprocal: false,
      };
    }
    const direct = this.latest(pairKey(fromCurrency, toCurrency), onDate);
    if (direct !== null) {
      return {
        from_currency: fromCurrency,
        to_currency: toCurrency,
        rate_date: direct.rate_date,
        rate_micros: direct.rate_micros,
        reciprocal: false,
      };
    }
    const reverse = this.latest(pairKey(toCurrency, fromCurrency), onDate);
    if (reverse !== null) {
      return {
        from_currency: toCurrency,
        to_currency: fromCurrency,
        rate_date: reverse.rate_date,
        rate_micros: reverse.rate_micros,
        reciprocal: true,
      };
    }
    return null;
  }

  /** Convert an amount and return the applied rate, or null when unavailable. */
  convert(
    amountMinor: number,
    fromCurrency: string,
    toCurrency: string,
    onDate: string,
  ): { amount_minor: number; rate: AppliedFxRate } | null {
    const rate = this.resolve(fromCurrency, toCurrency, onDate);
    if (rate === null) {
      return null;
    }
    return {
      amount_minor: convertMinor(amountMinor, rate.rate_micros, rate.reciprocal),
      rate,
    };
  }

  private latest(pair: string, onDate: string): RateQuote | null {
    const quotes = this.quotes.get(pair);
    if (!quotes || quotes.length === 0) {
      return null;
    }
    let low = 0;
    let high = quotes.length;
    while (low < high) {
      const middle = (low + high) >> 1;
      if (quotes[middle].rate_date <= onDate) {
        low = middle + 1;
      } else {
        high = middle;
      }
    }
    return low === 0 ? null : quotes[low - 1];
  }
}

function appliedRateKey(rate: AppliedFxRate): string {
  return [
    rate.from_currency,
    rate.to_currency,
    rate.rate_date,
    rate.reciprocal ? "1" : "0",
  ].join("\u0000");
}

/** Accumulate conversion counts and deduplicated applied rates. */
class ConversionTracker {
  converted = 0;
  excluded = 0;
  private readonly rates = new Map<string, AppliedFxRate>();

  recordConversion(rate: AppliedFxRate): void {
    this.converted += 1;
    this.recordRate(rate);
  }

  recordExcluded(): void {
    this.excluded += 1;
  }

  recordRate(rate: AppliedFxRate): void {
    const key = appliedRateKey(rate);
    if (!this.rates.has(key)) {
      this.rates.set(key, rate);
    }
  }

  appliedRates(): AppliedFxRate[] {
    return [...this.rates.values()].sort(compareAppliedRates);
  }
}

function compareAppliedRates(left: AppliedFxRate, right: AppliedFxRate): number {
  return (
    compareText(left.from_currency, right.from_currency) ||
    compareText(left.to_currency, right.to_currency) ||
    compareText(left.rate_date, right.rate_date) ||
    Number(left.reciprocal) - Number(right.reciprocal)
  );
}

/** True when `value` is a month the API would accept. */
export function isReportMonth(value: string): boolean {
  const match = MONTH_KEY.exec(value);
  if (!match) {
    return false;
  }
  const year = Number(match[1]);
  const month = Number(match[2]);
  return year >= MIN_YEAR && year <= MAX_YEAR && month >= 1 && month <= 12;
}

/** Trims and uppercases a currency, rejecting anything outside 3-10 uppercase alphanumeric characters. */
export function normalizeLocalCurrency(value: string): string {
  const normalized = value.trim().toUpperCase();
  if (!/^[A-Z0-9]{3,10}$/.test(normalized)) {
    throw new RangeError("currency must be a 3-10 character uppercase code");
  }
  return normalized;
}

/**
 * Balances per account: opening balance plus every transaction of the account,
 * ordered by `created_at, id`. Archived accounts are excluded unless asked for.
 */
export function localAccountBalances(
  ledger: LocalLedgerRows,
  includeArchived: boolean,
): AccountBalance[] {
  const sums = new Map<string, number>();
  for (const transaction of ledger.transactions) {
    sums.set(
      transaction.account_id,
      (sums.get(transaction.account_id) ?? 0) + transaction.amount_minor,
    );
  }
  return [...ledger.accounts]
    .filter((account) => includeArchived || account.archived_at === null)
    .sort((left, right) => compareRows(left, right))
    .map((account) => ({
      account_id: account.id,
      name: account.name,
      currency: account.currency,
      balance_minor: account.opening_balance_minor + (sums.get(account.id) ?? 0),
    }));
}

/**
 * Budget progress for a month, mirroring `services/budgets.py`.
 *
 * The window comes from the budget period and the requested month; spent is
 * the sum of the expense transactions in the budget currency inside the window,
 * restricted to the category subtree when the budget names a category. Foreign
 * expenses convert at their transaction date when a rate applies; rows with no
 * resolvable rate are counted as excluded and do not change spent.
 */
export function localBudgetStatus(
  ledger: LocalLedgerRows,
  month: string,
  period?: string | null,
): BudgetStatus[] {
  const categories = new Map(ledger.categories.map((row) => [row.id, row]));
  const children = new Map<string | null, string[]>();
  for (const row of ledger.categories) {
    const siblings = children.get(row.parent_id) ?? [];
    siblings.push(row.id);
    children.set(row.parent_id, siblings);
  }
  const resolver = new LocalFxResolver(ledger.fxRates);

  return [...ledger.budgets]
    .filter((budget) => period == null || budget.period === period)
    .sort((left, right) => compareRows(left, right))
    .map((budget) => {
      const [windowStart, windowEnd] = periodBounds(budget.period, month);
      const subtree =
        budget.category_id === null ? null : categorySubtree(budget.category_id, children);
      const tracker = new ConversionTracker();
      let spent = 0;
      for (const transaction of ledger.transactions) {
        if (transaction.amount_minor >= 0) {
          continue;
        }
        if (transaction.date < windowStart || transaction.date >= windowEnd) {
          continue;
        }
        if (
          subtree !== null &&
          (transaction.category_id === null || !subtree.has(transaction.category_id))
        ) {
          continue;
        }
        if (transaction.currency === budget.currency) {
          spent += -transaction.amount_minor;
          continue;
        }
        const result = resolver.convert(
          transaction.amount_minor,
          transaction.currency,
          budget.currency,
          transaction.date,
        );
        if (result === null) {
          tracker.recordExcluded();
          continue;
        }
        tracker.recordConversion(result.rate);
        spent += -result.amount_minor;
      }
      const remaining = budget.amount_minor - spent;
      const percent =
        budget.amount_minor === 0 ? 0 : Math.floor((spent * 100) / budget.amount_minor);
      const alert: BudgetAlert =
        spent > budget.amount_minor ? "over" : percent >= 80 ? "warning" : "ok";
      const category = budget.category_id === null ? null : categories.get(budget.category_id);
      return {
        budget_id: budget.id,
        category_id: budget.category_id,
        category_name: category?.name ?? null,
        currency: budget.currency,
        period: budget.period,
        window_start: windowStart,
        window_end: windowEnd,
        amount_minor: budget.amount_minor,
        spent_minor: spent,
        remaining_minor: remaining,
        percent,
        alert,
        converted_transactions: tracker.converted,
        excluded_transactions: tracker.excluded,
        applied_rates: tracker.appliedRates(),
      };
    });
}

/**
 * The monthly report for one currency, mirroring `services/reports.py`.
 *
 * Native rows count as they are; foreign rows convert at their transaction date
 * (subscriptions at the first day of the month). Income sums positive amounts,
 * expenses sum the absolute negative amounts and the tops count only expenses.
 * The note and metadata state how many rows converted, how many stayed
 * excluded and which rates applied.
 */
export function localMonthlyReport(
  ledger: LocalLedgerRows,
  month: string,
  currency: string,
): MonthlyReport {
  const [start, end] = monthBounds(month);
  const resolver = new LocalFxResolver(ledger.fxRates);
  const tracker = new ConversionTracker();
  const inMonth = ledger.transactions.filter(
    (transaction) => transaction.date >= start && transaction.date < end,
  );
  const categories = new Map(ledger.categories.map((row) => [row.id, row]));

  let income = 0;
  let expenses = 0;
  const categoryTotals = new Map<string | null, number>();
  const counterpartyTotals = new Map<string, number>();

  function recordExpense(transaction: Transaction, amount: number): void {
    categoryTotals.set(
      transaction.category_id,
      (categoryTotals.get(transaction.category_id) ?? 0) + amount,
    );
    const label =
      transaction.counterparty === null || transaction.counterparty === ""
        ? "Unknown"
        : transaction.counterparty;
    counterpartyTotals.set(label, (counterpartyTotals.get(label) ?? 0) + amount);
  }

  for (const transaction of inMonth) {
    if (transaction.currency === currency) {
      if (transaction.amount_minor > 0) {
        income += transaction.amount_minor;
      } else if (transaction.amount_minor < 0) {
        expenses += -transaction.amount_minor;
        recordExpense(transaction, -transaction.amount_minor);
      }
      continue;
    }
    const result = resolver.convert(
      transaction.amount_minor,
      transaction.currency,
      currency,
      transaction.date,
    );
    if (result === null) {
      tracker.recordExcluded();
      continue;
    }
    tracker.recordConversion(result.rate);
    const converted = result.amount_minor;
    if (converted > 0) {
      income += converted;
    } else if (converted < 0) {
      expenses += -converted;
      recordExpense(transaction, -converted);
    }
  }

  let subscriptionCount = 0;
  let subscriptionMonthly = 0;
  for (const subscription of ledger.subscriptions) {
    if (!ACTIVE_SUBSCRIPTION_STATUSES.has(subscription.status)) {
      continue;
    }
    let amount = subscription.amount_minor;
    if (subscription.currency !== currency) {
      const result = resolver.convert(
        subscription.amount_minor,
        subscription.currency,
        currency,
        start,
      );
      if (result === null) {
        continue;
      }
      amount = result.amount_minor;
      tracker.recordRate(result.rate);
    }
    subscriptionCount += 1;
    subscriptionMonthly += normalizedMonthlyMinor(amount, subscription.cadence);
  }

  const top_categories = [...categoryTotals.entries()]
    .map(([categoryId, amount]) => ({
      category_id: categoryId,
      name:
        categoryId === null
          ? "Uncategorized"
          : (categories.get(categoryId)?.name ?? "Uncategorized"),
      amount_minor: amount,
    }))
    .sort((left, right) => {
      const byAmount = right.amount_minor - left.amount_minor;
      if (byAmount !== 0) {
        return byAmount;
      }
      return (
        compareText(left.name, right.name) ||
        compareText(left.category_id ?? "", right.category_id ?? "")
      );
    })
    .slice(0, TOP_LIMIT);

  const top_counterparties = [...counterpartyTotals.entries()]
    .map(([counterparty, amount]) => ({ counterparty, amount_minor: amount }))
    .sort((left, right) => {
      const byAmount = right.amount_minor - left.amount_minor;
      if (byAmount !== 0) {
        return byAmount;
      }
      return compareText(left.counterparty, right.counterparty);
    })
    .slice(0, TOP_LIMIT);

  const appliedRates = tracker.appliedRates();
  const note =
    tracker.converted > 0 || appliedRates.length > 0
      ? `Converted ${tracker.converted} transactions to ${currency} using FX rates; ${tracker.excluded} transactions in other currencies are excluded because no FX rate applies.`
      : `Only ${currency} transactions are included; ${tracker.excluded} transactions in other currencies are excluded because v1 has no FX conversion.`;

  return {
    month,
    currency,
    income_minor: income,
    expenses_minor: expenses,
    net_minor: income - expenses,
    top_categories,
    top_counterparties,
    subscriptions: {
      count: subscriptionCount,
      monthly_minor: subscriptionMonthly,
    },
    budget_variance: localBudgetStatus(ledger, month).filter(
      (status) => status.currency === currency,
    ),
    excluded_transactions: tracker.excluded,
    note,
    converted_transactions: tracker.converted,
    applied_rates: appliedRates,
  };
}

/** Weekly `*52//12`, quarterly `//3`, yearly `//12`, monthly unchanged. */
function normalizedMonthlyMinor(amountMinor: number, cadence: string): number {
  switch (cadence) {
    case "weekly":
      return Math.floor((amountMinor * 52) / 12);
    case "quarterly":
      return Math.floor(amountMinor / 3);
    case "yearly":
      return Math.floor(amountMinor / 12);
    default:
      return amountMinor;
  }
}

function categorySubtree(
  categoryId: string,
  children: ReadonlyMap<string | null, readonly string[]>,
): Set<string> {
  const subtree = new Set<string>([categoryId]);
  const stack = [categoryId];
  while (stack.length > 0) {
    const current = stack.pop() as string;
    for (const child of children.get(current) ?? []) {
      if (!subtree.has(child)) {
        subtree.add(child);
        stack.push(child);
      }
    }
  }
  return subtree;
}

/** The first day of the month and the first day of the next one. */
function monthBounds(month: string): [string, string] {
  return [`${month}-01`, `${addMonths(month, 1)}-01`];
}

/** The window a budget period covers for a month, as ISO dates. */
function periodBounds(period: string, month: string): [string, string] {
  const year = Number(month.slice(0, 4));
  const monthNumber = Number(month.slice(5, 7));
  if (period === "quarter") {
    const firstMonth = Math.floor((monthNumber - 1) / 3) * 3 + 1;
    const start = `${year}-${pad(firstMonth)}-01`;
    return [start, `${addMonths(`${year}-${pad(firstMonth)}`, 3)}-01`];
  }
  if (period === "year") {
    return [`${year}-01-01`, `${year + 1}-01-01`];
  }
  if (period === "week") {
    const start = `${month}-01`;
    const end = new Date(`${start}T00:00:00Z`);
    end.setUTCDate(end.getUTCDate() + 7);
    return [start, end.toISOString().slice(0, 10)];
  }
  return monthBounds(month);
}

/** Adds whole months to a `YYYY-MM` key. */
function addMonths(month: string, months: number): string {
  const year = Number(month.slice(0, 4));
  const monthNumber = Number(month.slice(5, 7));
  const total = year * 12 + (monthNumber - 1) + months;
  return `${Math.floor(total / 12)}-${pad((total % 12) + 1)}`;
}

function pad(value: number): string {
  return String(value).padStart(2, "0");
}

function compareText(left: string, right: string): number {
  if (left === right) {
    return 0;
  }
  return left < right ? -1 : 1;
}

/** Orders rows the way the API list queries do: creation time, then id. */
function compareRows(left: { id: string; created_at: string }, right: { id: string; created_at: string }): number {
  return compareText(left.created_at, right.created_at) || compareText(left.id, right.id);
}
