import { cleanup, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";

import type { Account, Transaction } from "../lib/types";

const mocks = vi.hoisted(() => ({
  accounts: vi.fn(),
  categories: vi.fn(),
  transactions: vi.fn(),
}));

vi.mock("../lib/queries", () => ({
  useAccounts: () => ({ data: mocks.accounts() }),
  useCategories: () => ({ data: mocks.categories() }),
  useAllTransactions: () => ({ data: mocks.transactions() }),
}));

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    status: "authenticated",
    mode: "server",
    user: {
      id: "user-1",
      email: "user@example.com",
      base_currency: "USD",
      created_at: "2026-01-01T09:00:00Z",
    },
    profile: null,
  }),
}));

vi.mock("../lib/api", () => ({
  describeError: (error: unknown) => ({
    message: error instanceof Error ? error.message : String(error),
    requestId: null,
  }),
}));

vi.mock("../components/CashflowChart", () => ({
  CashflowChart: () => <div data-testid="cashflow-chart" />,
}));

import { DashboardPage } from "./DashboardPage";

function currentMonthDate(day: number): string {
  const now = new Date();
  const month = String(now.getMonth() + 1).padStart(2, "0");
  return `${now.getFullYear()}-${month}-${String(day).padStart(2, "0")}`;
}

const account: Account = {
  id: "acc-1",
  name: "Bank",
  type: "checking",
  currency: "USD",
  institution: null,
  opening_balance_minor: 0,
  archived_at: null,
  version: 1,
  created_at: "2026-01-01T00:00:00Z",
  updated_at: "2026-01-01T00:00:00Z",
};

function tx(overrides: Partial<Transaction>): Transaction {
  return {
    id: "tx-1",
    account_id: "acc-1",
    date: currentMonthDate(10),
    amount_minor: -1000,
    currency: "USD",
    counterparty: "Shop",
    description: null,
    category_id: null,
    notes: null,
    source: "manual",
    external_id: null,
    version: 1,
    created_at: "2026-01-01T00:00:00Z",
    updated_at: "2026-01-01T00:00:00Z",
    ...overrides,
  };
}

describe("DashboardPage cashflow", () => {
  afterEach(() => {
    cleanup();
  });

  it("excludes linked transfers from cashflow counts and the other-currency notice", async () => {
    mocks.accounts.mockReturnValue([account]);
    mocks.categories.mockReturnValue([]);
    mocks.transactions.mockReturnValue({
      items: [
        tx({ id: "tx-1", amount_minor: 100000 }),
        tx({ id: "tx-2", amount_minor: -20000 }),
        tx({ id: "tx-3", amount_minor: -500000, transfer_id: "transfer-1" }),
        tx({
          id: "tx-4",
          amount_minor: -1000,
          currency: "EUR",
          counterparty: "Bodega",
        }),
        tx({
          id: "tx-5",
          amount_minor: -5000,
          currency: "EUR",
          transfer_id: "transfer-2",
        }),
      ],
      truncated: false,
    });

    render(
      <MemoryRouter>
        <DashboardPage />
      </MemoryRouter>,
    );

    expect(await screen.findByText(/From 2 transactions in USD\./)).toBeTruthy();
    expect(
      screen.getByText(
        /1 transaction in other currencies is excluded from cashflow; this dashboard shows base-currency \(USD\) totals only\./,
      ),
    ).toBeTruthy();
    expect(screen.queryByText(/Add FX rates in Settings to convert them/)).toBeNull();
  });
});
