import { computeBalance } from "./money";
import type { Account, Transaction } from "./types";

/**
 * Balance per account: opening balance plus every non-deleted transaction.
 * Deletion happens server-side, so the list only contains live transactions.
 */
export function accountBalances(
  accounts: readonly Account[],
  transactions: readonly Transaction[],
): Map<string, number> {
  const sums = new Map<string, number>();
  for (const transaction of transactions) {
    sums.set(
      transaction.account_id,
      (sums.get(transaction.account_id) ?? 0) + transaction.amount_minor,
    );
  }
  const balances = new Map<string, number>();
  for (const account of accounts) {
    balances.set(
      account.id,
      computeBalance(account.opening_balance_minor, [sums.get(account.id) ?? 0]),
    );
  }
  return balances;
}
