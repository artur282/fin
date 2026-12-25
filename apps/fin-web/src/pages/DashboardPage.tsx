import { lazy, Suspense, useMemo } from "react";
import { Link } from "react-router-dom";

import { TransactionTable } from "../components/TransactionTable";
import {
  Badge,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  Spinner,
} from "../components/ui";
import { describeError } from "../lib/api";
import { useAuth } from "../lib/auth";
import { t } from "../lib/i18n";
import { accountBalances } from "../lib/balances";
import {
  MAX_TRANSACTION_PAGES,
  TRANSACTION_PAGE_LIMIT,
} from "../lib/constants";
import { monthRangeLabel } from "../lib/format";
import { formatMinor, monthlyCashflow, sumMinor } from "../lib/money";
import { useAccounts, useAllTransactions, useCategories } from "../lib/queries";

const CashflowChart = lazy(() =>
  import("../components/CashflowChart").then((module) => ({
    default: module.CashflowChart,
  })),
);

const linkButtonClass =
  "inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white";

export function DashboardPage() {
  const { user } = useAuth();
  const accountsQuery = useAccounts();
  const categoriesQuery = useCategories();
  const transactionsQuery = useAllTransactions();

  const accounts = accountsQuery.data ?? [];
  const categories = categoriesQuery.data ?? [];
  const allTransactions = transactionsQuery.data?.items ?? [];
  const truncated = transactionsQuery.data?.truncated ?? false;
  const currency = user?.base_currency ?? "EUR";

  const balances = useMemo(
    () => accountBalances(accounts, allTransactions),
    [accounts, allTransactions],
  );

  const buckets = monthlyCashflow(allTransactions, { months: 6, currency });
  const netMinor = sumMinor(buckets.map((bucket) => bucket.netMinor));
  const windowKeys = new Set(buckets.map((bucket) => bucket.key));
  const cashflowTransactions = allTransactions.filter(
    (transaction) => !transaction.transfer_id,
  );
  const cashflowCount = cashflowTransactions.filter(
    (transaction) =>
      transaction.currency.toUpperCase() === currency &&
      windowKeys.has(transaction.date.slice(0, 7)),
  ).length;
  const otherCurrencyCount = cashflowTransactions.filter(
    (transaction) =>
      transaction.currency.toUpperCase() !== currency &&
      windowKeys.has(transaction.date.slice(0, 7)),
  ).length;

  const latestTransactions = useMemo(
    () =>
      [...allTransactions]
        .sort(
          (left, right) =>
            right.date.localeCompare(left.date) ||
            right.created_at.localeCompare(left.created_at),
        )
        .slice(0, 10),
    [allTransactions],
  );

  const error =
    accountsQuery.error ?? transactionsQuery.error ?? categoriesQuery.error ?? null;
  const errorInfo = error ? describeError(error) : null;
  const loading = accountsQuery.isLoading || transactionsQuery.isLoading;

  return (
    <>
      <PageHeader
        title="Dashboard"
        description="Cashflow and balances computed from your real transactions."
      />

      {errorInfo ? (
        <div className="mb-4">
          <ErrorBanner message={errorInfo.message} requestId={errorInfo.requestId} />
        </div>
      ) : null}

      {loading ? (
        <Spinner label="Loading your finances" />
      ) : (
        <div className="space-y-4">
          {truncated ? (
            <p
              role="note"
              className="rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900"
            >
              {t(
                `Showing the first ${MAX_TRANSACTION_PAGES * TRANSACTION_PAGE_LIMIT} transactions (pagination cap). Balances and cashflow may be incomplete; the Transactions page exposes the full list with filters.`,
              )}
            </p>
          ) : null}

          {otherCurrencyCount > 0 ? (
            <p
              role="note"
              className="border-2 border-[#111] bg-white px-3 py-2 text-sm text-[#5f5f5f]"
            >
              {t(
                `${otherCurrencyCount} transaction${otherCurrencyCount === 1 ? "" : "s"} in other currencies ${otherCurrencyCount === 1 ? "is" : "are"} excluded from cashflow; this dashboard shows base-currency (${currency}) totals only. Reports and budgets convert them with the FX rates from Settings.`,
              )}
            </p>
          ) : null}

          <div className="grid items-start gap-4 lg:grid-cols-3">
            <Card
              title="Net cashflow"
              description={
                buckets.length > 0
                  ? t(`Last 6 months (${monthRangeLabel(buckets)})`)
                  : t("Last 6 months")
              }
            >
              {cashflowCount === 0 ? (
                <EmptyState
                  title="No transactions yet"
                  description="Add your first transaction to see cashflow computed from real data."
                  action={
                    <Link className={linkButtonClass} to="/transactions">
                      Add a transaction
                    </Link>
                  }
                />
              ) : (
                <>
                  <p
                    className={`text-3xl font-semibold tabular-nums ${
                      netMinor < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]"
                    }`}
                  >
                    {formatMinor(netMinor, currency)}
                  </p>
                  <p className="mt-1 text-sm text-slate-600">
                    {t(
                      `From ${cashflowCount} transaction${cashflowCount === 1 ? "" : "s"} in ${currency}.`,
                    )}
                  </p>
                </>
              )}
            </Card>

            <Card
              title="Monthly net cashflow"
              description={t(`Last 6 months in ${currency}`)}
              className="lg:col-span-2"
            >
              <Suspense fallback={<Spinner label="Loading chart" />}>
                <CashflowChart
                  buckets={buckets}
                  currency={currency}
                  hasTransactions={cashflowCount > 0}
                />
              </Suspense>
            </Card>

            <Card
              title="Accounts"
              description="Opening balance plus real transactions."
              actions={
                <Link className="inline-flex min-h-6 items-center pointer-coarse:min-h-11 text-[11px] font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]" to="/accounts">
                  Manage
                </Link>
              }
            >
              {accounts.length === 0 ? (
                <EmptyState
                  title="No accounts yet"
                  description="Create an account to start tracking balances."
                  action={
                    <Link className={linkButtonClass} to="/accounts">
                      Create an account
                    </Link>
                  }
                />
              ) : (
                <ul className="divide-y divide-slate-100">
                  {accounts.map((account) => (
                    <li
                      key={account.id}
                      className="flex flex-wrap items-center justify-between gap-2 py-2"
                    >
                      <div className="min-w-0">
                        <p className="flex flex-wrap items-center gap-2 text-sm font-medium text-slate-900">
                          <span className="truncate">{account.name}</span>
                          {account.archived_at ? <Badge>Archived</Badge> : null}
                        </p>
                        <p className="text-xs text-slate-500">{account.currency}</p>
                      </div>
                      <span className="text-sm font-semibold tabular-nums text-slate-900">
                        {formatMinor(balances.get(account.id) ?? 0, account.currency)}
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </Card>

            <Card
              title="Latest transactions"
              description="The 10 most recent transactions."
              actions={
                <Link className="inline-flex min-h-6 items-center pointer-coarse:min-h-11 text-[11px] font-bold uppercase tracking-[0.06em] text-[#c7261b] underline decoration-2 underline-offset-4 hover:text-[#111]" to="/transactions">
                  View all
                </Link>
              }
              className="lg:col-span-2"
            >
              {latestTransactions.length === 0 ? (
                <EmptyState
                  title="No transactions yet"
                  description="Transactions you add appear here, newest first."
                />
              ) : (
                <TransactionTable
                  transactions={latestTransactions}
                  accounts={accounts}
                  categories={categories}
                />
              )}
            </Card>
          </div>
        </div>
      )}
    </>
  );
}
