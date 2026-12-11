import { describe, expect, it } from "vitest";

import { accountBalances } from "./balances";
import type { Account, Transaction } from "./types";

function account(overrides: Partial<Account>): Account {
  return {
    id: "account-1",
    name: "Everyday",
    type: "checking",
    currency: "EUR",
    institution: null,
    opening_balance_minor: 10000,
    archived_at: null,
    version: 1,
    created_at: "2026-01-01T00:00:00Z",
    updated_at: "2026-01-01T00:00:00Z",
    ...overrides,
  };
}

function transaction(id: string, accountId: string, amountMinor: number): Transaction {
  return {
    id,
    account_id: accountId,
    date: "2026-12-01",
    amount_minor: amountMinor,
    currency: "EUR",
    counterparty: null,
    description: null,
    category_id: null,
    notes: null,
    source: "manual",
    external_id: null,
    version: 1,
    created_at: "2026-12-01T00:00:00Z",
    updated_at: "2026-12-01T00:00:00Z",
  };
}

describe("accountBalances", () => {
  it("adds transactions to each opening balance and ignores other accounts", () => {
    const accounts = [account({ id: "a" }), account({ id: "b", opening_balance_minor: -500 })];
    const transactions = [
      transaction("t1", "a", -2500),
      transaction("t2", "a", 1000),
      transaction("t3", "b", 500),
    ];
    const balances = accountBalances(accounts, transactions);
    expect(balances.get("a")).toBe(8500);
    expect(balances.get("b")).toBe(0);
  });

  it("returns the opening balance for accounts without transactions", () => {
    const balances = accountBalances([account({ id: "empty" })], []);
    expect(balances.get("empty")).toBe(10000);
  });
});
