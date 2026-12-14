/**
 * Local calculations for a device-only ledger.
 *
 * These functions mirror the server rules in
 * `apps/fin-api/src/fin_api/services/reports.py` and
 * `apps/fin-api/src/fin_api/services/budgets.py` exactly, over the same API
 * shapes the server serializes, so a local profile sees the numbers a server
 * profile would see for the same rows. They are pure: the caller reads the
 * native mirror and passes the rows in.
 *
 * The v1 currency rule holds here too: a report covers exactly one currency
 * and never converts, and the report counts the transactions it excluded.
 */

import type {
  Account,
  AccountBalance,
  Budget,
  BudgetAlert,
  BudgetStatus,
  Category,
  MonthlyReport,
  ReportCategoryTotal,
  ReportCounterpartyTotal,
  Subscription,
  Transaction,
} from "./types";

/** The live rows the local reader projects from the native mirror. */
export interface LocalLedgerRows {
  accounts: readonly Account[];
  categories: readonly Category[];
  transactions: readonly Transaction[];
  subscriptions: readonly Subscription[];
  budgets: readonly Budget[];
}

/** The top lists the report keeps, exactly like the server. */
const TOP_LIMIT = 5;
/** The subscription statuses the report counts. */
const ACTIVE_SUBSCRIPTION_STATUSES = new Set(["detected", "confirmed"]);
/** The month range the API accepts. */
const MONTH_KEY = /^(\d{4})-(\d{2})$/;
const MIN_YEAR = 1900;
const MAX_YEAR = 2100;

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

/** Trims and uppercases a currency, rejecting anything that is not ISO-shaped. */
export function normalizeLocalCurrency(value: string): string {
  const normalized = value.trim().toUpperCase();
  if (!/^[A-Z]{3}$/.test(normalized)) {
    throw new RangeError("currency must be a three-letter ISO-4217 code");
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
 * restricted to the category subtree when the budget names a category.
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

  return [...ledger.budgets]
    .filter((budget) => period == null || budget.period === period)
    .sort((left, right) => compareRows(left, right))
    .map((budget) => {
      const [windowStart, windowEnd] = periodBounds(budget.period, month);
      const subtree =
        budget.category_id === null ? null : categorySubtree(budget.category_id, children);
      let spent = 0;
      for (const transaction of ledger.transactions) {
        if (transaction.currency !== budget.currency) {
          continue;
        }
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
        spent += -transaction.amount_minor;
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
      };
    });
}

/**
 * The monthly report for one currency, mirroring `services/reports.py`.
 *
 * Income sums positive amounts, expenses sum the absolute negative amounts and
 * the tops count only expenses. Subscriptions with a `detected` or `confirmed`
 * status are normalized to a monthly figure. The note and the excluded count
 * state the v1 rule: no FX conversion.
 */
export function localMonthlyReport(
  ledger: LocalLedgerRows,
  month: string,
  currency: string,
): MonthlyReport {
  const [start, end] = monthBounds(month);
  const inMonth = ledger.transactions.filter(
    (transaction) => transaction.date >= start && transaction.date < end,
  );
  const inCurrency = inMonth.filter((transaction) => transaction.currency === currency);

  let income = 0;
  let expenses = 0;
  for (const transaction of inCurrency) {
    if (transaction.amount_minor > 0) {
      income += transaction.amount_minor;
    } else if (transaction.amount_minor < 0) {
      expenses += -transaction.amount_minor;
    }
  }

  const categories = new Map(ledger.categories.map((row) => [row.id, row]));
  const subscriptions = ledger.subscriptions.filter(
    (row) => row.currency === currency && ACTIVE_SUBSCRIPTION_STATUSES.has(row.status),
  );

  return {
    month,
    currency,
    income_minor: income,
    expenses_minor: expenses,
    net_minor: income - expenses,
    top_categories: topCategories(inCurrency, categories),
    top_counterparties: topCounterparties(inCurrency),
    subscriptions: {
      count: subscriptions.length,
      monthly_minor: subscriptions.reduce(
        (total, row) => total + normalizedMonthlyMinor(row),
        0,
      ),
    },
    budget_variance: localBudgetStatus(ledger, month).filter(
      (status) => status.currency === currency,
    ),
    excluded_transactions: inMonth.filter(
      (transaction) => transaction.currency !== currency,
    ).length,
    note: `Only ${currency} transactions are included; ${
      inMonth.filter((transaction) => transaction.currency !== currency).length
    } transactions in other currencies are excluded because v1 has no FX conversion.`,
  };
}

function topCategories(
  transactions: readonly Transaction[],
  categories: ReadonlyMap<string, Category>,
): ReportCategoryTotal[] {
  const totals = new Map<string | null, number>();
  for (const transaction of transactions) {
    if (transaction.amount_minor >= 0) {
      continue;
    }
    totals.set(
      transaction.category_id,
      (totals.get(transaction.category_id) ?? 0) + -transaction.amount_minor,
    );
  }
  return [...totals.entries()]
    .map(([categoryId, amount]) => ({
      category_id: categoryId,
      name: categoryId === null ? "Uncategorized" : (categories.get(categoryId)?.name ?? "Uncategorized"),
      amount_minor: amount,
    }))
    .sort((left, right) => {
      const byAmount = right.amount_minor - left.amount_minor;
      if (byAmount !== 0) {
        return byAmount;
      }
      return compareText(left.name, right.name) || compareText(left.category_id ?? "", right.category_id ?? "");
    })
    .slice(0, TOP_LIMIT);
}

function topCounterparties(transactions: readonly Transaction[]): ReportCounterpartyTotal[] {
  const totals = new Map<string, number>();
  for (const transaction of transactions) {
    if (transaction.amount_minor >= 0) {
      continue;
    }
    const label =
      transaction.counterparty === null || transaction.counterparty === ""
        ? "Unknown"
        : transaction.counterparty;
    totals.set(label, (totals.get(label) ?? 0) + -transaction.amount_minor);
  }
  return [...totals.entries()]
    .map(([counterparty, amount]) => ({ counterparty, amount_minor: amount }))
    .sort((left, right) => {
      const byAmount = right.amount_minor - left.amount_minor;
      if (byAmount !== 0) {
        return byAmount;
      }
      return compareText(left.counterparty, right.counterparty);
    })
    .slice(0, TOP_LIMIT);
}

/** Weekly `*52//12`, quarterly `//3`, yearly `//12`, monthly unchanged. */
function normalizedMonthlyMinor(subscription: Subscription): number {
  switch (subscription.cadence) {
    case "weekly":
      return Math.floor((subscription.amount_minor * 52) / 12);
    case "quarterly":
      return Math.floor(subscription.amount_minor / 3);
    case "yearly":
      return Math.floor(subscription.amount_minor / 12);
    default:
      return subscription.amount_minor;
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