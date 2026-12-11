import type { AccountType } from "./types";

export const ACCOUNT_TYPES: ReadonlyArray<{ value: AccountType; label: string }> = [
  { value: "checking", label: "Checking" },
  { value: "savings", label: "Savings" },
  { value: "cash", label: "Cash" },
  { value: "credit_card", label: "Credit card" },
  { value: "loan", label: "Loan" },
  { value: "other", label: "Other" },
];

const ACCOUNT_TYPE_LABELS: Record<string, string> = Object.fromEntries(
  ACCOUNT_TYPES.map((item) => [item.value, item.label]),
);

export function accountTypeLabel(type: string): string {
  return ACCOUNT_TYPE_LABELS[type] ?? type.replace(/_/g, " ");
}

export const CURRENCY_OPTIONS = ["EUR", "USD", "VES", "GBP", "ARS", "MXN"] as const;

export const TRANSACTION_PAGE_SIZES = [25, 50, 100, 200] as const;
export const DEFAULT_TRANSACTION_PAGE_SIZE = 50;

/** The dashboard walks transaction pages up to this cap for balances and cashflow. */
export const MAX_TRANSACTION_PAGES = 50;
export const TRANSACTION_PAGE_LIMIT = 200;
