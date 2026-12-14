import { describe, expect, it } from "vitest";

import {
  isReportMonth,
  localAccountBalances,
  localBudgetStatus,
  localMonthlyReport,
  normalizeLocalCurrency,
  type LocalLedgerRows,
} from "./local-ledger";
import type { Account, Budget, Category, Subscription, Transaction } from "./types";

const STAMP = "2026-01-01T00:00:00.000Z";

function account(overrides: Partial<Account> & { id: string }): Account {
  return {
    name: "Account",
    type: "checking",
    currency: "EUR",
    institution: null,
    opening_balance_minor: 0,
    archived_at: null,
    version: 1,
    created_at: STAMP,
    updated_at: STAMP,
    ...overrides,
  };
}

function category(overrides: Partial<Category> & { id: string }): Category {
  return {
    parent_id: null,
    name: "Category",
    kind: "expense",
    color: null,
    version: 1,
    created_at: STAMP,
    updated_at: STAMP,
    ...overrides,
  };
}

function transaction(overrides: Partial<Transaction> & { id: string }): Transaction {
  return {
    account_id: "acc-1",
    date: "2026-12-02",
    amount_minor: -1_000,
    currency: "EUR",
    counterparty: null,
    description: null,
    category_id: null,
    notes: null,
    source: "manual",
    external_id: null,
    version: 1,
    created_at: STAMP,
    updated_at: STAMP,
    ...overrides,
  };
}

function budget(overrides: Partial<Budget> & { id: string }): Budget {
  return {
    category_id: null,
    period: "month",
    amount_minor: 10_000,
    currency: "EUR",
    rollover: false,
    version: 1,
    created_at: STAMP,
    updated_at: STAMP,
    ...overrides,
  };
}

function subscription(overrides: Partial<Subscription> & { id: string }): Subscription {
  return {
    merchant: "Merchant",
    amount_minor: 1_000,
    currency: "EUR",
    cadence: "monthly",
    next_renewal: "2027-01-01",
    status: "confirmed",
    confidence: 90,
    version: 1,
    created_at: STAMP,
    updated_at: STAMP,
    ...overrides,
  };
}

const ledger: LocalLedgerRows = {
  accounts: [
    account({ id: "acc-1", name: "Everyday", opening_balance_minor: 10_000 }),
    account({
      id: "acc-2",
      name: "Old savings",
      opening_balance_minor: 5_000,
      archived_at: "2026-11-01T00:00:00.000Z",
      created_at: "2026-02-01T00:00:00.000Z",
    }),
    account({
      id: "acc-3",
      name: "Dollars",
      currency: "USD",
      created_at: "2026-03-01T00:00:00.000Z",
    }),
  ],
  categories: [
    category({ id: "cat-groceries", name: "Groceries" }),
    category({ id: "cat-groceries-child", name: "Food sub", parent_id: "cat-groceries" }),
    category({ id: "cat-rent", name: "Rent" }),
    category({ id: "cat-transport", name: "Transport" }),
    category({ id: "cat-salary", name: "Salary", kind: "income" }),
  ],
  transactions: [
    transaction({ id: "tx-1", amount_minor: -1_500, category_id: "cat-groceries", counterparty: "Mercadona" }),
    transaction({ id: "tx-2", date: "2026-12-03", amount_minor: -2_500, category_id: "cat-rent", counterparty: null }),
    transaction({ id: "tx-3", date: "2026-12-05", amount_minor: 300_000, category_id: "cat-salary" }),
    transaction({ id: "tx-4", date: "2026-12-06", amount_minor: -500, category_id: "cat-groceries", counterparty: "" }),
    transaction({ id: "tx-5", date: "2026-11-30", amount_minor: -999 }),
    transaction({
      id: "tx-6",
      date: "2026-12-07",
      amount_minor: -1_000,
      currency: "USD",
      account_id: "acc-3",
      counterparty: "Amazon",
    }),
    transaction({
      id: "tx-7",
      date: "2026-12-08",
      amount_minor: -200,
      category_id: "cat-transport",
      counterparty: "Uber",
      account_id: "acc-2",
    }),
    transaction({
      id: "tx-8",
      date: "2026-12-09",
      amount_minor: -1_000,
      category_id: "cat-groceries-child",
      counterparty: "Lidl",
    }),
    transaction({ id: "tx-9", date: "2026-12-10", amount_minor: -700, category_id: null }),
  ],
  subscriptions: [
    subscription({ id: "sub-weekly", amount_minor: 100, cadence: "weekly" }),
    subscription({ id: "sub-monthly", amount_minor: 999 }),
    subscription({ id: "sub-quarterly", amount_minor: 3_000, cadence: "quarterly" }),
    subscription({ id: "sub-yearly", amount_minor: 24_000, cadence: "yearly" }),
    subscription({ id: "sub-ignored", amount_minor: 5_000, status: "ignored" }),
    subscription({ id: "sub-usd", amount_minor: 2_000, currency: "USD" }),
  ],
  budgets: [
    budget({
      id: "bud-month-root",
      category_id: "cat-groceries",
      amount_minor: 10_000,
      created_at: "2026-01-01T00:00:00.000Z",
    }),
    budget({
      id: "bud-month-all",
      amount_minor: 4_000,
      created_at: "2026-01-02T00:00:00.000Z",
    }),
    budget({
      id: "bud-quarter",
      category_id: "cat-groceries",
      period: "quarter",
      amount_minor: 1_000,
      created_at: "2026-01-03T00:00:00.000Z",
    }),
    budget({
      id: "bud-year",
      category_id: "cat-groceries",
      period: "year",
      amount_minor: 3_300,
      created_at: "2026-01-04T00:00:00.000Z",
    }),
    budget({
      id: "bud-usd",
      amount_minor: 100_000,
      currency: "USD",
      created_at: "2026-01-05T00:00:00.000Z",
    }),
  ],
};

describe("local account balances", () => {
  it("adds every transaction to its account opening balance, archived excluded by default", () => {
    expect(localAccountBalances(ledger, false)).toEqual([
      { account_id: "acc-1", name: "Everyday", currency: "EUR", balance_minor: 302_801 },
      { account_id: "acc-3", name: "Dollars", currency: "USD", balance_minor: -1_000 },
    ]);
  });

  it("includes archived accounts on request and orders by created_at then id", () => {
    const balances = localAccountBalances(ledger, true);
    expect(balances.map((row) => row.account_id)).toEqual(["acc-1", "acc-2", "acc-3"]);
    expect(balances[1]).toEqual({
      account_id: "acc-2",
      name: "Old savings",
      currency: "EUR",
      balance_minor: 4_800,
    });
  });

  it("reports an account with no transactions as its opening balance", () => {
    expect(
      localAccountBalances(
        { accounts: [account({ id: "solo", opening_balance_minor: 700 })], categories: [], transactions: [], subscriptions: [], budgets: [] },
        false,
      ),
    ).toEqual([{ account_id: "solo", name: "Account", currency: "EUR", balance_minor: 700 }]);
  });
});

describe("local budget status", () => {
  it("mirrors the server window, subtree spend, percent and alerts", () => {
    const statuses = localBudgetStatus(ledger, "2026-12");
    expect(statuses.map((status) => status.budget_id)).toEqual([
      "bud-month-root",
      "bud-month-all",
      "bud-quarter",
      "bud-year",
      "bud-usd",
    ]);

    const root = statuses[0];
    expect(root).toEqual({
      budget_id: "bud-month-root",
      category_id: "cat-groceries",
      category_name: "Groceries",
      currency: "EUR",
      period: "month",
      window_start: "2026-12-01",
      window_end: "2027-01-01",
      amount_minor: 10_000,
      spent_minor: 3_000,
      remaining_minor: 7_000,
      percent: 30,
      alert: "ok",
    });

    const everything = statuses[1];
    expect(everything.spent_minor).toBe(6_400);
    expect(everything.percent).toBe(160);
    expect(everything.alert).toBe("over");
    expect(everything.category_name).toBeNull();

    const quarter = statuses[2];
    expect(quarter.window_start).toBe("2026-10-01");
    expect(quarter.window_end).toBe("2027-01-01");
    expect(quarter.spent_minor).toBe(3_000);
    expect(quarter.alert).toBe("over");

    const year = statuses[3];
    expect(year.window_start).toBe("2026-01-01");
    expect(year.window_end).toBe("2027-01-01");
    expect(year.spent_minor).toBe(3_000);
    expect(year.percent).toBe(90);
    expect(year.alert).toBe("warning");

    const usd = statuses[4];
    expect(usd.spent_minor).toBe(1_000);
    expect(usd.alert).toBe("ok");
  });

  it("filters by period without changing the month window", () => {
    const quarter = localBudgetStatus(ledger, "2026-12", "quarter");
    expect(quarter.map((status) => status.budget_id)).toEqual(["bud-quarter"]);
    expect(quarter[0].window_start).toBe("2026-10-01");

    expect(localBudgetStatus(ledger, "2026-12", "year").map((status) => status.budget_id)).toEqual([
      "bud-year",
    ]);
  });

  it("keeps a deleted category id in the subtree but reports no name", () => {
    const deletedCategoryLedger: LocalLedgerRows = {
      ...ledger,
      categories: ledger.categories.filter((row) => row.id !== "cat-rent"),
      budgets: [budget({ id: "bud-rent", category_id: "cat-rent", amount_minor: 5_000 })],
    };
    const [status] = localBudgetStatus(deletedCategoryLedger, "2026-12");
    expect(status.spent_minor).toBe(2_500);
    expect(status.category_name).toBeNull();
  });
  it("turns 80 percent into a warning and overspending into an alert", () => {
    function alertFor(amount: number, spent: number) {
      const [status] = localBudgetStatus(
        {
          accounts: [],
          categories: [],
          transactions: [
            transaction({ id: "tx-spent", amount_minor: -spent, account_id: "acc-1" }),
          ],
          subscriptions: [],
          budgets: [budget({ id: "bud", amount_minor: amount })],
        },
        "2026-12",
      );
      return status;
    }

    expect(alertFor(1_000, 799)).toMatchObject({ percent: 79, alert: "ok" });
    expect(alertFor(1_000, 800)).toMatchObject({ percent: 80, alert: "warning" });
    expect(alertFor(1_000, 1_000)).toMatchObject({ percent: 100, alert: "warning" });
    expect(alertFor(1_000, 1_001)).toMatchObject({ percent: 100, alert: "over" });
  });
});

describe("local monthly report", () => {
  it("mirrors the server totals, tops, subscriptions, variance and note", () => {
    const report = localMonthlyReport(ledger, "2026-12", "EUR");

    expect(report).toEqual({
      month: "2026-12",
      currency: "EUR",
      income_minor: 300_000,
      expenses_minor: 6_400,
      net_minor: 293_600,
      top_categories: [
        { category_id: "cat-rent", name: "Rent", amount_minor: 2_500 },
        { category_id: "cat-groceries", name: "Groceries", amount_minor: 2_000 },
        { category_id: "cat-groceries-child", name: "Food sub", amount_minor: 1_000 },
        { category_id: null, name: "Uncategorized", amount_minor: 700 },
        { category_id: "cat-transport", name: "Transport", amount_minor: 200 },
      ],
      top_counterparties: [
        { counterparty: "Unknown", amount_minor: 3_700 },
        { counterparty: "Mercadona", amount_minor: 1_500 },
        { counterparty: "Lidl", amount_minor: 1_000 },
        { counterparty: "Uber", amount_minor: 200 },
      ],
      subscriptions: { count: 4, monthly_minor: 4_432 },
      budget_variance: localBudgetStatus(ledger, "2026-12").filter(
        (status) => status.currency === "EUR",
      ),
      excluded_transactions: 1,
      note: "Only EUR transactions are included; 1 transactions in other currencies are excluded because v1 has no FX conversion.",
    });
  });

  it("caps the tops at five rows and keeps the API tie order", () => {
    const many = {
      ...ledger,
      categories: [
        ...ledger.categories,
        category({ id: "cat-zeta", name: "Zeta" }),
        category({ id: "cat-alpha", name: "Alpha" }),
      ],
      transactions: [
        ...ledger.transactions,
        transaction({ id: "tx-zeta", amount_minor: -400, category_id: "cat-zeta", counterparty: "Zeta Co" }),
        transaction({ id: "tx-alpha", amount_minor: -400, category_id: "cat-alpha", counterparty: "Alpha Co" }),
      ],
    };
    const report = localMonthlyReport(many, "2026-12", "EUR");
    expect(report.top_categories).toHaveLength(5);
    expect(report.top_categories.map((row) => row.name)).toEqual([
      "Rent",
      "Groceries",
      "Food sub",
      "Uncategorized",
      "Alpha",
    ]);
    expect(report.top_counterparties).toHaveLength(5);
    expect(report.top_counterparties.map((row) => row.counterparty)).toEqual([
      "Unknown",
      "Mercadona",
      "Lidl",
      "Alpha Co",
      "Zeta Co",
    ]);
  });

  it("returns an empty report for a month with no rows", () => {
    const report = localMonthlyReport(ledger, "2025-01", "EUR");
    expect(report.income_minor).toBe(0);
    expect(report.expenses_minor).toBe(0);
    expect(report.net_minor).toBe(0);
    expect(report.top_categories).toEqual([]);
    expect(report.top_counterparties).toEqual([]);
    expect(report.excluded_transactions).toBe(0);
    expect(report.note).toBe(
      "Only EUR transactions are included; 0 transactions in other currencies are excluded because v1 has no FX conversion.",
    );
  });
});

describe("local report inputs", () => {
  it("accepts the same months the API accepts", () => {
    expect(isReportMonth("2026-12")).toBe(true);
    expect(isReportMonth("1900-01")).toBe(true);
    expect(isReportMonth("2100-12")).toBe(true);
    for (const value of ["2026-13", "2026-00", "1899-12", "2101-01", "2026-1", "December"]) {
      expect(isReportMonth(value)).toBe(false);
    }
  });

  it("normalizes a currency like the API does", () => {
    expect(normalizeLocalCurrency(" eur ")).toBe("EUR");
    for (const value of ["EU", "EURO", "E1R"]) {
      expect(() => normalizeLocalCurrency(value)).toThrow(
        "currency must be a three-letter ISO-4217 code",
      );
    }
  });
});