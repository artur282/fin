import { useMemo, useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError, type ErrorInfo } from "../lib/api";
import { useAuth } from "../lib/auth";
import { accountBalances } from "../lib/balances";
import { ACCOUNT_TYPES, accountTypeLabel } from "../lib/constants";
import {
  DEFAULT_CURRENCY,
  formatMinor,
  isValidCurrencyCode,
  normalizeCurrency,
  parseAmountToMinor,
} from "../lib/money";
import { queryKeys, useAccounts, useAllTransactions } from "../lib/queries";
import type { Account, AccountType } from "../lib/types";

const DEFAULT_FORM = {
  name: "",
  type: "checking" as AccountType,
  currency: DEFAULT_CURRENCY,
  institution: "",
  opening: "0.00",
};

type AccountForm = typeof DEFAULT_FORM;

export function AccountsPage() {
  const { user } = useAuth();
  const baseCurrency = (() => {
    const candidate = normalizeCurrency(user?.base_currency ?? DEFAULT_CURRENCY);
    return isValidCurrencyCode(candidate) ? candidate : DEFAULT_CURRENCY;
  })();
  const queryClient = useQueryClient();
  const accountsQuery = useAccounts();
  const transactionsQuery = useAllTransactions();

  const accounts = accountsQuery.data ?? [];
  const transactions = transactionsQuery.data?.items ?? [];
  const truncated = transactionsQuery.data?.truncated ?? false;

  const balances = useMemo(
    () => accountBalances(accounts, transactions),
    [accounts, transactions],
  );
  const sortedAccounts = useMemo(
    () =>
      [...accounts].sort(
        (left, right) =>
          Number(Boolean(left.archived_at)) - Number(Boolean(right.archived_at)) ||
          left.name.localeCompare(right.name),
      ),
    [accounts],
  );

  const [form, setForm] = useState<AccountForm>({
    ...DEFAULT_FORM,
    currency: baseCurrency,
  });
  const [error, setError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const createMutation = useMutation({
    mutationFn: api.createAccount,
    onSuccess: (account) => {
      setForm({ ...DEFAULT_FORM, currency: baseCurrency });
      setError(null);
      setNotice(`${account.name} created.`);
      void queryClient.invalidateQueries({ queryKey: queryKeys.accounts });
    },
    onError: (caught) => {
      setNotice(null);
      setError(describeError(caught));
    },
  });

  const archiveMutation = useMutation({
    mutationFn: api.archiveAccount,
    onSuccess: (account) => {
      setError(null);
      setNotice(`${account.name} archived.`);
      void queryClient.invalidateQueries({ queryKey: queryKeys.accounts });
    },
    onError: (caught) => {
      setNotice(null);
      setError(describeError(caught));
    },
  });

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setNotice(null);

    const name = form.name.trim();
    if (!name) {
      setError({ message: "Enter an account name.", requestId: null });
      return;
    }

    const currency = normalizeCurrency(form.currency);
    if (!isValidCurrencyCode(currency)) {
      setError({
        message: "Currency must be a 3-10 character uppercase code.",
        requestId: null,
      });
      return;
    }

    let openingBalanceMinor: number;
    try {
      openingBalanceMinor = parseAmountToMinor(form.opening.trim() || "0", currency);
    } catch (caught) {
      setError(describeError(caught));
      return;
    }

    createMutation.mutate({
      name,
      type: form.type,
      currency,
      institution: form.institution.trim() || null,
      opening_balance_minor: openingBalanceMinor,
    });
  }

  function handleArchive(account: Account) {
    const confirmed = window.confirm(
      `Archive "${account.name}"? It stays visible but cannot be selected for new transactions.`,
    );
    if (!confirmed) {
      return;
    }
    setError(null);
    setNotice(null);
    archiveMutation.mutate(account.id);
  }

  const queryError = accountsQuery.error ?? transactionsQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;

  return (
    <>
      <PageHeader
        title="Accounts"
        description="Balances are the opening balance plus every non-deleted transaction."
      />

      {queryErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={queryErrorInfo.message}
            requestId={queryErrorInfo.requestId}
          />
        </div>
      ) : null}

      {error ? (
        <div className="mb-4">
          <ErrorBanner message={error.message} requestId={error.requestId} />
        </div>
      ) : null}

      {notice ? (
        <p
          role="status"
          className="mb-4 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
        >
          {notice}
        </p>
      ) : null}

      <div className="grid items-start gap-4 lg:grid-cols-3">
        <Card
          title="Your accounts"
          description="Active accounts sort first; archived accounts stay visible."
          className="lg:col-span-2"
        >
          {accountsQuery.isLoading ? (
            <Spinner label="Loading accounts" />
          ) : sortedAccounts.length === 0 ? (
            <EmptyState
              title="No accounts yet"
              description="Create your first account with the form on this page."
            />
          ) : (
            <>
              {truncated ? (
                <p
                  role="note"
                  className="mb-3 rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900"
                >
                  Transaction pagination cap reached; some balances may be incomplete.
                </p>
              ) : null}
              <ul className="divide-y divide-slate-100">
                {sortedAccounts.map((account) => (
                  <li
                    key={account.id}
                    className="flex flex-wrap items-center justify-between gap-3 py-3"
                  >
                    <div className="min-w-0">
                      <p className="flex flex-wrap items-center gap-2 text-sm font-medium text-slate-900">
                        <span className="truncate">{account.name}</span>
                        {account.archived_at ? <Badge>Archived</Badge> : null}
                      </p>
                      <p className="mt-0.5 text-xs text-slate-500">
                        {accountTypeLabel(account.type)} · {account.currency}
                        {account.institution ? ` · ${account.institution}` : ""}
                      </p>
                    </div>
                    <div className="flex items-center gap-3">
                      <span className="text-sm font-semibold tabular-nums text-slate-900">
                        {formatMinor(balances.get(account.id) ?? 0, account.currency)}
                      </span>
                      {account.archived_at ? null : (
                        <Button
                          variant="secondary"
                          onClick={() => handleArchive(account)}
                          disabled={archiveMutation.isPending}
                        >
                          Archive
                        </Button>
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            </>
          )}
        </Card>

        <Card title="Add account" description="Opening balances are money, not floats.">
          <form className="space-y-4" onSubmit={handleSubmit}>
            <TextField
              label="Name"
              required
              maxLength={120}
              value={form.name}
              onChange={(event) => setForm({ ...form, name: event.target.value })}
            />
            <SelectField
              label="Type"
              value={form.type}
              onChange={(event) =>
                setForm({ ...form, type: event.target.value as AccountType })
              }
            >
              {ACCOUNT_TYPES.map((type) => (
                <option key={type.value} value={type.value}>
                  {type.label}
                </option>
              ))}
            </SelectField>
            <TextField
              label="Currency"
              required
              maxLength={10}
              autoComplete="off"
              spellCheck={false}
              hint="Currency code of 3-10 letters or digits, for example EUR or USDC. Defaults to your default currency; change it for this account."
              value={form.currency}
              onChange={(event) =>
                setForm({ ...form, currency: event.target.value.toUpperCase() })
              }
            />
            <TextField
              label="Institution"
              maxLength={120}
              hint="Optional. The bank or place that holds the account."
              value={form.institution}
              onChange={(event) => setForm({ ...form, institution: event.target.value })}
            />
            <TextField
              label="Opening balance"
              inputMode="decimal"
              required
              hint="Decimal amount, for example 120.50. Stored as integer minor units."
              value={form.opening}
              onChange={(event) => setForm({ ...form, opening: event.target.value })}
            />
            <Button type="submit" className="w-full" disabled={createMutation.isPending}>
              {createMutation.isPending ? "Creating…" : "Create account"}
            </Button>
          </form>
        </Card>
      </div>
    </>
  );
}
