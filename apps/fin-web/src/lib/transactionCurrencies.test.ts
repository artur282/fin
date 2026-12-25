import { describe, expect, it } from "vitest";

import type { Account } from "./types";
import {
  accountForCurrency,
  initialTransactionSelection,
  transactionCurrencyChoices,
} from "./transactionCurrencies";

function account(
  id: string,
  currency: string,
  archivedAt: string | null = null,
): Account {
  return {
    id,
    name: id,
    type: "checking",
    currency,
    institution: null,
    opening_balance_minor: 0,
    archived_at: archivedAt,
    version: 1,
    created_at: "2026-01-01T00:00:00Z",
    updated_at: "2026-01-01T00:00:00Z",
  };
}

describe("transaction currency choices", () => {
  it("groups active accounts by currency and puts the default first", () => {
    const choices = transactionCurrencyChoices(
      [
        account("usd-1", "USD"),
        account("ves-1", "VES"),
        account("usd-2", "USD"),
        account("usdc", "USDC"),
        account("old", "EUR", "2026-02-01T00:00:00Z"),
      ],
      null,
      "VES",
    );
    expect(choices.map((choice) => choice.currency)).toEqual(["VES", "USD", "USDC"]);
    expect(choices.find((choice) => choice.currency === "USD")?.accounts).toHaveLength(2);
    expect(choices.some((choice) => choice.currency === "EUR")).toBe(false);
  });

  it("keeps an archived account selectable when editing its own transaction", () => {
    const choices = transactionCurrencyChoices(
      [account("usd-1", "USD"), account("old", "EUR", "2026-02-01T00:00:00Z")],
      "old",
      "USD",
    );
    expect(choices.map((choice) => choice.currency)).toEqual(["USD", "EUR"]);
  });

  it("starts with an account in the default currency, otherwise the first account", () => {
    const choices = transactionCurrencyChoices(
      [account("eur-1", "EUR"), account("usdc-1", "USDC")],
      null,
      "USD",
    );
    expect(initialTransactionSelection(choices, "USD")).toEqual({
      account_id: "eur-1",
      currency: "EUR",
    });
    const withDefault = transactionCurrencyChoices(
      [account("eur-1", "EUR"), account("usd-1", "USD")],
      null,
      "USD",
    );
    expect(initialTransactionSelection(withDefault, "USD")).toEqual({
      account_id: "usd-1",
      currency: "USD",
    });
    expect(initialTransactionSelection([], "USD")).toEqual({
      account_id: "",
      currency: "",
    });
  });

  it("picks an account matching the chosen currency and keeps the current one when possible", () => {
    const choices = transactionCurrencyChoices(
      [account("usd-1", "USD"), account("usd-2", "USD"), account("ves-1", "VES")],
      null,
      "USD",
    );
    expect(accountForCurrency(choices, "USD", "usd-2")?.id).toBe("usd-2");
    expect(accountForCurrency(choices, "USD", "missing")?.id).toBe("usd-1");
    expect(accountForCurrency(choices, "VES")?.id).toBe("ves-1");
    expect(accountForCurrency(choices, "GBP")).toBeUndefined();
  });
});
