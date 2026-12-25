import type { Account } from "./types";

export interface TransactionCurrencyChoice {
  currency: string;
  accounts: Account[];
}

/**
 * Currencies available for a transaction. Each transaction still belongs to
 * one account (the API requires the transaction currency to match its account),
 * so choosing a currency narrows the account selector to accounts in it.
 * Frozen accounts are only offered when editing their own transaction.
 */
export function transactionCurrencyChoices(
  accounts: Account[],
  editingAccountId: string | null,
  defaultCurrency: string,
): TransactionCurrencyChoice[] {
  const eligible = accounts.filter(
    (account) => !account.archived_at || account.id === editingAccountId,
  );
  const grouped = new Map<string, Account[]>();
  for (const account of eligible) {
    const list = grouped.get(account.currency) ?? [];
    list.push(account);
    grouped.set(account.currency, list);
  }
  const currencies = [...grouped.keys()].sort((left, right) => {
    if (left === defaultCurrency) return -1;
    if (right === defaultCurrency) return 1;
    return left.localeCompare(right);
  });
  return currencies.map((currency) => ({
    currency,
    accounts: grouped.get(currency) ?? [],
  }));
}

export function initialTransactionSelection(
  choices: TransactionCurrencyChoice[],
  defaultCurrency: string,
): { account_id: string; currency: string } {
  const choice =
    choices.find((candidate) => candidate.currency === defaultCurrency) ?? choices[0];
  const account = choice?.accounts[0];
  return {
    account_id: account?.id ?? "",
    currency: choice?.currency ?? "",
  };
}

export function accountForCurrency(
  choices: TransactionCurrencyChoice[],
  currency: string,
  keepAccountId?: string | null,
): Account | undefined {
  const accounts = choices.find((choice) => choice.currency === currency)?.accounts ?? [];
  if (keepAccountId) {
    const kept = accounts.find((account) => account.id === keepAccountId);
    if (kept) return kept;
  }
  return accounts[0];
}
