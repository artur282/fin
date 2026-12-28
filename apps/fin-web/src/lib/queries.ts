import { useQuery } from "@tanstack/react-query";

import { api } from "./api";
import { MAX_TRANSACTION_PAGES, TRANSACTION_PAGE_LIMIT } from "./constants";
import type { Transaction, TransactionFilters } from "./types";

export const queryKeys = {
  me: ["me"] as const,
  accounts: ["accounts"] as const,
  categories: ["categories"] as const,
  expenseCategories: ["categories", "expense"] as const,
  devices: ["devices"] as const,
  transactions: ["transactions"] as const,
  transactionList: (filters: TransactionFilters) => ["transactions", "list", filters] as const,
  allTransactions: ["transactions", "all"] as const,
  subscriptions: ["subscriptions"] as const,
  budgets: ["budgets"] as const,
  budgetStatus: (month: string) => ["budgets", "status", month] as const,
  budgetSuggestions: (months: number) => ["budgets", "suggestions", months] as const,
  goals: ["goals"] as const,
  fxRates: ["fx-rates"] as const,
  reports: ["reports"] as const,
  monthlyReport: (month: string, currency?: string) =>
    ["reports", "monthly", month, currency ?? ""] as const,
  forecast: ["forecast"] as const,
  forecastMonths: (months: number, currency?: string) =>
    ["forecast", months, currency ?? ""] as const,
  imports: ["imports"] as const,
  anomalies: ["anomalies"] as const,
  aiStatus: ["ai", "status"] as const,
  aiProviders: ["ai", "providers"] as const,
};

export function useAnomalies(explain = false, enabled = true) {
  return useQuery({
    queryKey: [...queryKeys.anomalies, explain ? "explained" : "plain"] as const,
    queryFn: () => api.anomalies(explain),
    enabled,
  });
}

export function useAccounts() {
  return useQuery({ queryKey: queryKeys.accounts, queryFn: api.accounts });
}

export function useCategories() {
  return useQuery({ queryKey: queryKeys.categories, queryFn: api.categories });
}

export function useExpenseCategories() {
  return useQuery({
    queryKey: queryKeys.expenseCategories,
    queryFn: api.expenseCategories,
    staleTime: 5 * 60_000,
  });
}

export function useSubscriptions() {
  return useQuery({ queryKey: queryKeys.subscriptions, queryFn: () => api.subscriptions() });
}

export function useBudgetStatus(month: string) {
  return useQuery({
    queryKey: queryKeys.budgetStatus(month),
    queryFn: () => api.budgetStatus(month),
  });
}

export function useBudgetSuggestions(months = 3, enabled = true) {
  return useQuery({
    queryKey: queryKeys.budgetSuggestions(months),
    queryFn: () => api.budgetSuggestions(months),
    enabled,
  });
}

export function useGoals() {
  return useQuery({ queryKey: queryKeys.goals, queryFn: api.goals });
}

export function useFxRates() {
  return useQuery({ queryKey: queryKeys.fxRates, queryFn: api.fxRates });
}

export function useMonthlyReport(month: string, currency?: string, enabled = true) {
  return useQuery({
    queryKey: queryKeys.monthlyReport(month, currency),
    queryFn: () => api.monthlyReport(month, currency),
    enabled,
  });
}

export function useForecast(months: number, currency?: string, enabled = true) {
  return useQuery({
    queryKey: queryKeys.forecastMonths(months, currency),
    queryFn: () => api.forecast(months, currency),
    enabled,
  });
}

export function useImports() {
  return useQuery({ queryKey: queryKeys.imports, queryFn: api.imports });
}

export function useMe() {
  return useQuery({ queryKey: queryKeys.me, queryFn: api.me });
}

export function useDevices() {
  return useQuery({ queryKey: queryKeys.devices, queryFn: api.devices });
}

export function useAIStatus() {
  return useQuery({
    queryKey: queryKeys.aiStatus,
    queryFn: api.aiStatus,
    staleTime: 60_000,
  });
}

export function useAIProviders() {
  return useQuery({ queryKey: queryKeys.aiProviders, queryFn: api.aiProviders });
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
