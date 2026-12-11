import { useQuery } from "@tanstack/react-query";

import { api } from "./api";
import { MAX_TRANSACTION_PAGES, TRANSACTION_PAGE_LIMIT } from "./constants";
import type { Transaction, TransactionFilters } from "./types";

export const queryKeys = {
  me: ["me"] as const,
  accounts: ["accounts"] as const,
  categories: ["categories"] as const,
  devices: ["devices"] as const,
  transactions: ["transactions"] as const,
  transactionList: (filters: TransactionFilters) => ["transactions", "list", filters] as const,
  allTransactions: ["transactions", "all"] as const,
};

export function useAccounts() {
  return useQuery({ queryKey: queryKeys.accounts, queryFn: api.accounts });
}

export function useCategories() {
  return useQuery({ queryKey: queryKeys.categories, queryFn: api.categories });
}

export function useMe() {
  return useQuery({ queryKey: queryKeys.me, queryFn: api.me });
}

export function useDevices() {
  return useQuery({ queryKey: queryKeys.devices, queryFn: api.devices });
}

export interface AllTransactionsResult {
  items: Transaction[];
  truncated: boolean;
}

/**
 * Walk the cursor API until exhausted (or the honest page cap).
 * Balances and cashflow must come from real rows, never from estimates.
 */
export async function fetchAllTransactions(): Promise<AllTransactionsResult> {
  const items: Transaction[] = [];
  let cursor: string | null = null;

  for (let page = 0; page < MAX_TRANSACTION_PAGES; page += 1) {
    const result = await api.transactions({
      limit: TRANSACTION_PAGE_LIMIT,
      ...(cursor ? { cursor } : {}),
    });
    items.push(...result.items);
    cursor = result.next_cursor;
    if (!cursor) {
      return { items, truncated: false };
    }
  }

  return { items, truncated: true };
}

export function useAllTransactions() {
  return useQuery({
    queryKey: queryKeys.allTransactions,
    queryFn: fetchAllTransactions,
    staleTime: 60_000,
  });
}
