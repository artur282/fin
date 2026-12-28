import { useEffect, useMemo, useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";

import { TransactionTable } from "../components/TransactionTable";
import {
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
import { t } from "../lib/i18n";
import {
  DEFAULT_TRANSACTION_PAGE_SIZE,
  TRANSACTION_PAGE_SIZES,
} from "../lib/constants";
import { todayIsoDate } from "../lib/format";
import {
  DEFAULT_CURRENCY,
  isValidCurrencyCode,
  minorUnitDigits,
  normalizeCurrency,
  parseAmountToMinor,
} from "../lib/money";
import {
  accountForCurrency,
  initialTransactionSelection,
  transactionCurrencyChoices,
} from "../lib/transactionCurrencies";
import { queryKeys, useAccounts, useCategories } from "../lib/queries";
import type {
  Transaction,
  TransactionCreateInput,
  TransactionUpdateInput,
} from "../lib/types";

interface AppliedFilters {
  from: string;
  to: string;
  account: string;
  q: string;
  limit: number;
}

const DEFAULT_FILTERS: AppliedFilters = {
  from: "",
  to: "",
  account: "",
  q: "",
  limit: DEFAULT_TRANSACTION_PAGE_SIZE,
};

function readFilters(params: URLSearchParams): AppliedFilters {
  const parsedLimit = Number(params.get("limit"));
  const limit = TRANSACTION_PAGE_SIZES.some((size) => size === parsedLimit)
    ? parsedLimit
    : DEFAULT_TRANSACTION_PAGE_SIZE;
  return {
    from: params.get("from") ?? "",
    to: params.get("to") ?? "",
    account: params.get("account") ?? "",
    q: params.get("q") ?? "",
    limit,
  };
}

const linkButtonClass =
  "inline-flex items-center justify-center border-2 border-[#111] bg-[#c7261b] px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-white transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white";

export function TransactionsPage() {
  const { user, mode } = useAuth();
  const defaultCurrency = (() => {
    const candidate = normalizeCurrency(user?.base_currency ?? DEFAULT_CURRENCY);
    return isValidCurrencyCode(candidate) ? candidate : DEFAULT_CURRENCY;
  })();
  const queryClient = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const applied = readFilters(searchParams);
  const [draft, setDraft] = useState<AppliedFilters>(applied);

  useEffect(() => {
    setDraft(readFilters(searchParams));
  }, [searchParams]);

  const accountsQuery = useAccounts();
  const categoriesQuery = useCategories();
  const accounts = accountsQuery.data ?? [];
  const categories = categoriesQuery.data ?? [];

  const activeAccounts = useMemo(
    () => accounts.filter((account) => !account.archived_at),
    [accounts],
  );
  const sortedCategories = useMemo(
    () => [...categories].sort((left, right) => left.name.localeCompare(right.name)),
    [categories],
  );

  const listQuery = useInfiniteQuery({
    queryKey: queryKeys.transactionList({
      from: applied.from,
      to: applied.to,
      account_id: applied.account,
      q: applied.q,
      limit: applied.limit,
    }),
    queryFn: ({ pageParam }) =>
      api.transactions({
        from: applied.from || undefined,
        to: applied.to || undefined,
        account_id: applied.account || undefined,
        q: applied.q || undefined,
        limit: applied.limit,
        ...(pageParam ? { cursor: pageParam } : {}),
      }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.next_cursor ?? null,
  });

  const transactions = listQuery.data?.pages.flatMap((page) => page.items) ?? [];

  const [form, setForm] = useState({
    account_id: "",
    currency: "",
    date: todayIsoDate(),
    amount: "",
    counterparty: "",
    description: "",
    category_id: "",
  });
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [savedMessage, setSavedMessage] = useState<string | null>(null);
  const [editing, setEditing] = useState<Transaction | null>(null);

  const [transfer, setTransfer] = useState({
    from_account_id: "",
    to_account_id: "",
    date: todayIsoDate(),
    amount: "",
    to_amount: "",
    description: "",
  });
  const [transferError, setTransferError] = useState<ErrorInfo | null>(null);
  const [transferSaved, setTransferSaved] = useState(false);

  const selectableAccounts = editing
    ? accounts.filter(
        (account) => !account.archived_at || account.id === editing.account_id,
      )
    : activeAccounts;
  const currencyChoices = useMemo(
    () => transactionCurrencyChoices(accounts, editing?.account_id ?? null, defaultCurrency),
    [accounts, editing?.account_id, defaultCurrency],
  );
  const selectedAccount = selectableAccounts.find(
    (account) => account.id === form.account_id,
  );
  const selectedCurrency = selectedAccount?.currency ?? form.currency;
  const accountsForCurrency =
    currencyChoices.find((choice) => choice.currency === selectedCurrency)?.accounts ??
    selectableAccounts;

  useEffect(() => {
    if (editing) {
      return;
    }
    if (activeAccounts.some((account) => account.id === form.account_id)) {
      return;
    }
    const initial = initialTransactionSelection(
      transactionCurrencyChoices(accounts, null, defaultCurrency),
      defaultCurrency,
    );
    if (initial.account_id !== form.account_id || initial.currency !== form.currency) {
      setForm((previous) => ({ ...previous, ...initial }));
    }
  }, [accounts, activeAccounts, editing, form.account_id, form.currency, defaultCurrency]);

  const createMutation = useMutation({
    mutationFn: api.createTransaction,
    onSuccess: () => {
      setForm((previous) => ({
        ...previous,
        amount: "",
        counterparty: "",
        description: "",
        category_id: "",
      }));
      setFormError(null);
      setSavedMessage("Transaction saved.");
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setSavedMessage(null);
      setFormError(describeError(caught));
    },
  });

  const updateMutation = useMutation({
    mutationFn: (input: { id: string; body: TransactionUpdateInput }) =>
      api.updateTransaction(input.id, input.body),
    onSuccess: () => {
      setEditing(null);
      setForm((previous) => ({
        ...previous,
        amount: "",
        counterparty: "",
        description: "",
        category_id: "",
      }));
      setFormError(null);
      setSavedMessage("Transaction updated.");
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setSavedMessage(null);
      setFormError(describeError(caught));
    },
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteTransaction,
    onSuccess: (_data, id) => {
      setEditing((current) => (current?.id === id ? null : current));
      setFormError(null);
      setSavedMessage("Transaction deleted.");
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setSavedMessage(null);
      setFormError(describeError(caught));
    },
  });

  const transferMutation = useMutation({
    mutationFn: api.createTransfer,
    onSuccess: () => {
      setTransfer((previous) => ({
        ...previous,
        amount: "",
        to_amount: "",
        description: "",
      }));
      setTransferError(null);
      setTransferSaved(true);
      void queryClient.invalidateQueries();
    },
    onError: (caught) => {
      setTransferSaved(false);
      setTransferError(describeError(caught));
    },
  });

  function handleTransferSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setTransferSaved(false);
    setTransferError(null);
    const fromAccount = activeAccounts.find(
      (candidate) => candidate.id === transfer.from_account_id,
    );
    const toAccount = activeAccounts.find(
      (candidate) => candidate.id === transfer.to_account_id,
    );
    if (!fromAccount) {
      setTransferError({ message: "Choose a source account.", requestId: null });
      return;
    }
    if (!toAccount) {
      setTransferError({ message: "Choose a destination account.", requestId: null });
      return;
    }
    if (fromAccount.id === toAccount.id) {
      setTransferError({ message: "Choose two different accounts.", requestId: null });
      return;
    }
    if (!transfer.date) {
      setTransferError({ message: "Choose a date.", requestId: null });
      return;
    }
    let amountMinor: number;
    try {
      amountMinor = parseAmountToMinor(transfer.amount, fromAccount.currency);
    } catch (caught) {
      setTransferError(describeError(caught));
      return;
    }
    if (amountMinor <= 0) {
      setTransferError({ message: "Amount must be greater than zero.", requestId: null });
      return;
    }
    let toAmountMinor: number | undefined;
    if (transfer.to_amount.trim() !== "") {
      try {
        toAmountMinor = parseAmountToMinor(transfer.to_amount, toAccount.currency);
      } catch (caught) {
        setTransferError(describeError(caught));
        return;
      }
      if (toAmountMinor <= 0) {
        setTransferError({
          message: "Target amount must be greater than zero.",
          requestId: null,
        });
        return;
      }
    }
    transferMutation.mutate({
      from_account_id: fromAccount.id,
      to_account_id: toAccount.id,
      date: transfer.date,
      amount_minor: amountMinor,
      ...(toAmountMinor !== undefined ? { to_amount_minor: toAmountMinor } : {}),
      description: transfer.description.trim() || null,
    });
  }

  function applyFilters(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const next = new URLSearchParams();
    if (draft.from) next.set("from", draft.from);
    if (draft.to) next.set("to", draft.to);
    if (draft.account) next.set("account", draft.account);
    if (draft.q.trim()) next.set("q", draft.q.trim());
    if (draft.limit !== DEFAULT_TRANSACTION_PAGE_SIZE) {
      next.set("limit", String(draft.limit));
    }
    setSearchParams(next);
  }

  function clearFilters() {
    setDraft({ ...DEFAULT_FILTERS });
    setSearchParams(new URLSearchParams());
  }

  function startEdit(transaction: Transaction) {
    const digits = minorUnitDigits(transaction.currency);
    const amount = (transaction.amount_minor / 10 ** digits).toFixed(digits);
    setEditing(transaction);
    setSavedMessage(null);
    setFormError(null);
    setForm({
      account_id: transaction.account_id,
      currency: transaction.currency,
      date: transaction.date,
      amount,
      counterparty: transaction.counterparty ?? "",
      description: transaction.description ?? "",
      category_id: transaction.category_id ?? "",
    });
    if (typeof window !== "undefined") {
      document.getElementById("add-transaction")?.scrollIntoView?.({ behavior: "smooth" });
    }
  }

  function cancelEdit() {
    setEditing(null);
    setFormError(null);
    setForm((previous) => ({
      ...previous,
      amount: "",
      counterparty: "",
      description: "",
      category_id: "",
    }));
  }

  function handleDelete(transaction: Transaction) {
    const label = transaction.counterparty ?? transaction.description ?? "this transaction";
    if (!window.confirm(`Delete "${label}"? This cannot be undone.`)) {
      return;
    }
    setSavedMessage(null);
    setFormError(null);
    deleteMutation.mutate(transaction.id);
  }

  function handleCurrencyChange(currency: string) {
    const nextAccount = accountForCurrency(
      currencyChoices,
      currency,
      editing?.account_id ?? form.account_id,
    );
    setForm((previous) => ({
      ...previous,
      currency,
      account_id: nextAccount?.id ?? "",
    }));
  }

  function handleAccountChange(accountId: string) {
    const nextAccount = accounts.find((account) => account.id === accountId);
    setForm((previous) => ({
      ...previous,
      account_id: accountId,
      currency: nextAccount?.currency ?? previous.currency,
    }));
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSavedMessage(null);
    setFormError(null);

    const editAccount = editing
      ? accounts.find((candidate) => candidate.id === form.account_id)
      : undefined;
    const account = editing
      ? editAccount
      : activeAccounts.find((candidate) => candidate.id === form.account_id);
    if (!account) {
      setFormError({ message: "Choose an account.", requestId: null });
      return;
    }
    if (!form.date) {
      setFormError({ message: "Choose a date.", requestId: null });
      return;
    }
    if (!isValidCurrencyCode(account.currency)) {
      setFormError({
        message: "The selected account has an invalid currency code.",
        requestId: null,
      });
      return;
    }

    let amountMinor: number;
    try {
      amountMinor = parseAmountToMinor(form.amount, account.currency);
    } catch (caught) {
      setFormError(describeError(caught));
      return;
    }
    if (amountMinor === 0) {
      setFormError({ message: "Amount must not be zero.", requestId: null });
      return;
    }

    const payload: TransactionCreateInput = {
      account_id: account.id,
      date: form.date,
      amount_minor: amountMinor,
      currency: account.currency,
      counterparty: form.counterparty.trim() || null,
      description: form.description.trim() || null,
      category_id: form.category_id || null,
    };
    if (editing) {
      updateMutation.mutate({ id: editing.id, body: payload });
    } else {
      createMutation.mutate(payload);
    }
  }

  const supportingError = accountsQuery.error ?? categoriesQuery.error ?? null;
  const supportingErrorInfo = supportingError ? describeError(supportingError) : null;
  const listError = listQuery.error;
  const listErrorInfo = listError ? describeError(listError) : null;

  return (
    <>
      <PageHeader
        title="Transactions"
        description="Filter the ledger, page through results and record new transactions."
        actions={
          <a
            href="#add-transaction"
            className="inline-flex items-center justify-center border-2 border-[#111] bg-white px-4 py-2 text-[11px] font-bold uppercase tracking-[0.12em] text-[#111] transition pointer-coarse:min-h-11 hover:bg-[#111] hover:text-white"
          >
            Add transaction
          </a>
        }
      />

      {supportingErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={supportingErrorInfo.message}
            requestId={supportingErrorInfo.requestId}
          />
        </div>
      ) : null}

      <div className="space-y-4">
        <Card title="Filters" description="Filters are kept in the URL so they survive reloads.">
          <form className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4" onSubmit={applyFilters}>
            <TextField
              label="From"
              type="date"
              value={draft.from}
              onChange={(event) => setDraft({ ...draft, from: event.target.value })}
            />
            <TextField
              label="To"
              type="date"
              value={draft.to}
              onChange={(event) => setDraft({ ...draft, to: event.target.value })}
            />
            <SelectField
              label="Account"
              value={draft.account}
              onChange={(event) => setDraft({ ...draft, account: event.target.value })}
            >
              <option value="">All accounts</option>
              {accounts.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name}
                </option>
              ))}
            </SelectField>
            <TextField
              label="Search text"
              placeholder="Counterparty or description"
              value={draft.q}
              onChange={(event) => setDraft({ ...draft, q: event.target.value })}
            />
            <SelectField
              label="Rows per page"
              value={String(draft.limit)}
              onChange={(event) =>
                setDraft({ ...draft, limit: Number(event.target.value) })
              }
            >
              {TRANSACTION_PAGE_SIZES.map((size) => (
                <option key={size} value={size}>
                  {size}
                </option>
              ))}
            </SelectField>
            <div className="flex flex-wrap items-end gap-2 sm:col-span-2 lg:col-span-3">
              <Button type="submit">Apply filters</Button>
              <Button variant="secondary" onClick={clearFilters}>
                Clear
              </Button>
            </div>
          </form>
        </Card>

        <Card
          title="Ledger"
          description={
            listQuery.hasNextPage
              ? "More transactions are available."
              : "All matching transactions are loaded."
          }
        >
          {listErrorInfo ? (
            <div className="mb-4">
              <ErrorBanner
                message={listErrorInfo.message}
                requestId={listErrorInfo.requestId}
              />
            </div>
          ) : null}

          {listQuery.isPending ? <Spinner label="Loading transactions" /> : null}

          {!listQuery.isPending && !listError && transactions.length === 0 ? (
            <EmptyState
              title="No transactions match these filters"
              description="Adjust the filters or add a transaction below."
            />
          ) : null}

          {transactions.length > 0 ? (
            <TransactionTable
              transactions={transactions}
              accounts={accounts}
              categories={categories}
              onEdit={startEdit}
              onDelete={handleDelete}
            />
          ) : null}

          <div className="mt-4 flex flex-wrap items-center justify-between gap-3">
            <p className="text-xs text-slate-500">
              {t(
                `Showing ${transactions.length} loaded transaction${transactions.length === 1 ? "" : "s"}.`,
              )}
            </p>
            {listQuery.hasNextPage ? (
              <Button
                variant="secondary"
                onClick={() => void listQuery.fetchNextPage()}
                disabled={listQuery.isFetchingNextPage}
              >
                {listQuery.isFetchingNextPage ? "Loading…" : "Load more"}
              </Button>
            ) : null}
          </div>
        </Card>

        <div id="add-transaction" className="scroll-mt-24">
          <Card
            title={editing ? "Edit transaction" : "Add transaction"}
            description={
              editing
                ? "Update the fields and save; derived reports and budgets refresh."
                : "Amounts become integer minor units using the chosen currency."
            }
          >
          {activeAccounts.length === 0 ? (
            <EmptyState
              title="No active account available"
              description="Create a new account first; archived accounts cannot receive new transactions."
              action={
                <Link className={linkButtonClass} to="/accounts">
                  Go to accounts
                </Link>
              }
            />
          ) : (
            <form className="grid gap-3 sm:grid-cols-2" onSubmit={handleSubmit}>
              <SelectField
                label="Account"
                required
                value={form.account_id}
                onChange={(event) => handleAccountChange(event.target.value)}
              >
                {accountsForCurrency.map((account) => (
                  <option key={account.id} value={account.id}>
                    {account.name} ({account.currency})
                  </option>
                ))}
              </SelectField>
              <TextField
                label="Date"
                type="date"
                required
                value={form.date}
                onChange={(event) => setForm({ ...form, date: event.target.value })}
              />
              <TextField
                label="Amount"
                inputMode="decimal"
                required
                placeholder="-12.34"
                hint="Use a minus sign for expenses. Rounded at the currency precision."
                value={form.amount}
                onChange={(event) => setForm({ ...form, amount: event.target.value })}
              />
              <SelectField
                label="Currency"
                required
                value={selectedCurrency}
                onChange={(event) => handleCurrencyChange(event.target.value)}
                hint="Each expense can use any currency you hold. Pick a currency, then the account it belongs to."
              >
                {currencyChoices.map((choice) => (
                  <option key={choice.currency} value={choice.currency}>
                    {choice.currency}
                  </option>
                ))}
              </SelectField>
              <TextField
                label="Counterparty"
                maxLength={160}
                value={form.counterparty}
                onChange={(event) => setForm({ ...form, counterparty: event.target.value })}
              />
              <TextField
                label="Description"
                value={form.description}
                onChange={(event) => setForm({ ...form, description: event.target.value })}
              />
              <SelectField
                label="Category"
                value={form.category_id}
                onChange={(event) => setForm({ ...form, category_id: event.target.value })}
              >
                <option value="">Uncategorized</option>
                {sortedCategories.map((category) => (
                  <option key={category.id} value={category.id}>
                    {category.name}
                  </option>
                ))}
              </SelectField>
              <div className="flex flex-wrap items-end gap-2">
                <Button
                  type="submit"
                  disabled={createMutation.isPending || updateMutation.isPending}
                >
                  {editing
                    ? updateMutation.isPending
                      ? "Saving…"
                      : "Save changes"
                    : createMutation.isPending
                      ? "Saving…"
                      : "Add transaction"}
                </Button>
                {editing ? (
                  <Button
                    type="button"
                    variant="secondary"
                    onClick={cancelEdit}
                    disabled={updateMutation.isPending}
                  >
                    Cancel
                  </Button>
                ) : null}
              </div>

              <div className="space-y-2 sm:col-span-2">
                <ErrorBanner
                  message={formError?.message ?? null}
                  requestId={formError?.requestId}
                />
                {savedMessage ? (
                  <p role="status" className="text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]">
                    {savedMessage}
                  </p>
                ) : null}
              </div>
            </form>
          )}
          </Card>
        </div>

        {mode === "local" ? (
          <Card
            title="Transfer between accounts"
            description="Moves money between two accounts as linked transactions. Leave the target amount empty to use the stored FX rate on the transfer date."
          >
            <p className="text-sm text-slate-600">
              Transfers are not available in a device-only profile yet.
            </p>
          </Card>
        ) : (
        <Card
          title="Transfer between accounts"
          description="Moves money between two accounts as linked transactions. Leave the target amount empty to use the stored FX rate on the transfer date."
        >
          <form className="grid gap-3 sm:grid-cols-2" onSubmit={handleTransferSubmit}>
            <SelectField
              label="From account"
              required
              value={transfer.from_account_id}
              onChange={(event) =>
                setTransfer({ ...transfer, from_account_id: event.target.value })
              }
            >
              <option value="">Choose source</option>
              {activeAccounts.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name} ({account.currency})
                </option>
              ))}
            </SelectField>
            <SelectField
              label="To account"
              required
              value={transfer.to_account_id}
              onChange={(event) =>
                setTransfer({ ...transfer, to_account_id: event.target.value })
              }
            >
              <option value="">Choose destination</option>
              {activeAccounts.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name} ({account.currency})
                </option>
              ))}
            </SelectField>
            <TextField
              label="Transfer date"
              type="date"
              required
              value={transfer.date}
              onChange={(event) => setTransfer({ ...transfer, date: event.target.value })}
            />
            <TextField
              label="Transfer amount"
              inputMode="decimal"
              required
              placeholder="100.00"
              hint="Positive amount in the source account currency."
              value={transfer.amount}
              onChange={(event) => setTransfer({ ...transfer, amount: event.target.value })}
            />
            <TextField
              label="Target amount (optional)"
              inputMode="decimal"
              placeholder="Leave empty for FX rate"
              hint="Positive amount received in the destination currency."
              value={transfer.to_amount}
              onChange={(event) =>
                setTransfer({ ...transfer, to_amount: event.target.value })
              }
            />
            <TextField
              label="Transfer description"
              value={transfer.description}
              onChange={(event) =>
                setTransfer({ ...transfer, description: event.target.value })
              }
            />
            <div className="flex items-end">
              <Button type="submit" disabled={transferMutation.isPending}>
                {transferMutation.isPending ? "Transferring…" : "Transfer"}
              </Button>
            </div>
            <div className="space-y-2 sm:col-span-2">
              <ErrorBanner
                message={transferError?.message ?? null}
                requestId={transferError?.requestId}
              />
              {transferSaved ? (
                <p
                  role="status"
                  className="text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
                >
                  Transfer saved.
                </p>
              ) : null}
            </div>
          </form>
        </Card>
        )}
      </div>
    </>
  );
}
