import { useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import { ProgressBar } from "../components/ProgressBar";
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
import { t } from "../lib/i18n";
import { formatDate } from "../lib/format";
import {
  DEFAULT_CURRENCY,
  formatMinor,
  minorToDecimalString,
  parseAmountToMinor,
} from "../lib/money";
import {
  queryKeys,
  useBudgetStatus,
  useBudgetSuggestions,
  useExpenseCategories,
} from "../lib/queries";
import { currentMonthIso, monthLabel } from "../lib/reports";
import type { BudgetAlert, BudgetCreateInput, BudgetPeriod } from "../lib/types";

const PERIOD_LABELS: Record<string, string> = {
  week: "Weekly",
  month: "Monthly",
  quarter: "Quarterly",
  year: "Yearly",
};

const ALERT_LABELS: Record<BudgetAlert, string> = {
  ok: "On track",
  warning: "Near limit",
  over: "Over budget",
};

function periodLabel(period: string): string {
  return PERIOD_LABELS[period] ?? period;
}

function alertTone(alert: BudgetAlert): "success" | "warning" | "danger" {
  if (alert === "over") return "danger";
  if (alert === "warning") return "warning";
  return "success";
}

function barTone(alert: BudgetAlert): "teal" | "amber" | "red" {
  if (alert === "over") return "red";
  if (alert === "warning") return "amber";
  return "teal";
}

export function BudgetsPage() {
  const { user, mode } = useAuth();
  const localMode = mode === "local";
  const queryClient = useQueryClient();
  const currency = user?.base_currency ?? DEFAULT_CURRENCY;

  const [month, setMonth] = useState(currentMonthIso());
  const statusQuery = useBudgetStatus(month);
  const suggestionsQuery = useBudgetSuggestions(3, !localMode);
  const categoriesQuery = useExpenseCategories();
  const suggestions = suggestionsQuery.data ?? [];
  const statuses = statusQuery.data ?? [];
  const categories = categoriesQuery.data ?? [];

  const [form, setForm] = useState({
    category_id: "",
    period: "month" as BudgetPeriod,
    amount: "",
    rollover: false,
  });
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const createMutation = useMutation({
    mutationFn: (input: BudgetCreateInput) => api.createBudget(input),
    onSuccess: () => {
      setForm((previous) => ({ ...previous, amount: "" }));
      setFormError(null);
      setNotice("Budget created.");
      void queryClient.invalidateQueries({ queryKey: queryKeys.budgets });
    },
    onError: (caught) => {
      setNotice(null);
      setFormError(describeError(caught));
    },
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteBudget,
    onSuccess: () => {
      setFormError(null);
      setNotice("Budget deleted.");
      void queryClient.invalidateQueries({ queryKey: queryKeys.budgets });
    },
  });

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setFormError(null);
    setNotice(null);

    let amountMinor: number;
    try {
      amountMinor = parseAmountToMinor(form.amount, currency);
    } catch (caught) {
      setFormError(describeError(caught));
      return;
    }
    if (amountMinor <= 0) {
      setFormError({ message: "Amount must be greater than zero.", requestId: null });
      return;
    }

    createMutation.mutate({
      category_id: form.category_id || null,
      period: form.period,
      amount_minor: amountMinor,
      currency,
      rollover: form.rollover,
    });
  }

  function handleDelete(budgetId: string, categoryName: string | null) {
    const confirmed = window.confirm(
      `Delete the budget for "${categoryName ?? "all expense categories"}"?`,
    );
    if (!confirmed) {
      return;
    }
    setNotice(null);
    deleteMutation.mutate(budgetId);
  }

  const queryError = statusQuery.error ?? categoriesQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;
  const mutationErrorInfo = deleteMutation.error ? describeError(deleteMutation.error) : null;

  return (
    <>
      <PageHeader
        title="Budgets"
        description="Budgets count the whole category subtree, or every expense in the currency when no category is set."
        actions={
          <div className="w-56">
            <TextField
              label="Month"
              type="month"
              value={month}
              onChange={(event) => setMonth(event.target.value || currentMonthIso())}
            />
          </div>
        }
      />

      {queryErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={queryErrorInfo.message}
            requestId={queryErrorInfo.requestId}
          />
        </div>
      ) : null}

      {mutationErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={mutationErrorInfo.message}
            requestId={mutationErrorInfo.requestId}
          />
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

      <div className="mb-4">
        <Card
          title="Suggested budgets"
          description="Based on your average monthly spending in this currency over the last three months."
        >
          {localMode ? (
            <p className="text-sm text-slate-600">
              Budget suggestions are not available in a device-only profile yet.
            </p>
          ) : suggestionsQuery.isPending ? (
            <Spinner label="Loading suggestions" />
          ) : suggestions.length === 0 ? (
            <p className="text-sm text-slate-600">No spending history to suggest budgets yet.</p>
          ) : (
            <ul className="divide-y divide-slate-100">
              {suggestions.map((item) => (
                <li
                  key={item.category_id}
                  className="flex flex-wrap items-center justify-between gap-2 py-2"
                >
                  <div>
                    <p className="text-sm font-medium text-slate-900">{t(item.category_name)}</p>
                    <p className="text-xs text-slate-500">
                      {t(
                        `Suggested ${formatMinor(item.suggested_amount_minor, item.currency)}/month` +
                          ` · average ${formatMinor(item.average_minor, item.currency)} over ${item.months_considered} months` +
                          ` (${item.months_with_spending} with spending)` +
                          (item.existing_budget_id ? " · budget exists" : ""),
                      )}
                    </p>
                  </div>
                  <Button
                    type="button"
                    onClick={() =>
                      setForm({
                        ...form,
                        category_id: item.category_id,
                        amount: minorToDecimalString(
                          item.suggested_amount_minor,
                          item.currency,
                        ),
                      })
                    }
                  >
                    Use suggestion
                  </Button>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </div>

      <div className="space-y-4">
        <Card
          title={`Budgets for ${monthLabel(month)}`}
          description="Spent amounts come from real transactions inside each budget window."
        >
          {statusQuery.isPending ? (
            <Spinner label="Loading budgets" />
          ) : statuses.length === 0 ? (
            <EmptyState
              title="No budgets yet"
              description="Create a budget below to track spending against one expense category or every expense."
            />
          ) : (
            <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
              {statuses.map((status) => {
                const name = status.category_name ?? "All expense categories";
                return (
                  <div
                    key={status.budget_id}
                    className="border-2 border-[#111] p-4"
                  >
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div className="min-w-0">
                        <p className="truncate text-sm font-semibold text-slate-900">
                          {t(name)}
                        </p>
                        <p className="mt-0.5 text-xs text-slate-500">
                          {t(`${periodLabel(status.period)} · ${status.currency}`)}
                        </p>
                      </div>
                      <Badge tone={alertTone(status.alert)}>
                        {ALERT_LABELS[status.alert]}
                      </Badge>
                    </div>

                    <div className="mt-3">
                      <ProgressBar
                        percent={status.percent}
                        tone={barTone(status.alert)}
                        label={`${name} budget usage`}
                      />
                    </div>
                    <p className="mt-2 text-sm text-slate-700">
                      {t(
                        `${formatMinor(status.spent_minor, status.currency)} of ${formatMinor(status.amount_minor, status.currency)} spent`,
                      )}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {t(
                        `${status.percent}% used · ${formatMinor(status.remaining_minor, status.currency)} remaining`,
                      )}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {formatDate(status.window_start)} – {formatDate(status.window_end)}
                    </p>

                    <div className="mt-3">
                      <Button
                        variant="danger"
                        onClick={() => handleDelete(status.budget_id, status.category_name)}
                        disabled={deleteMutation.isPending}
                      >
                        Delete
                      </Button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </Card>

        <Card
          title="Create budget"
          description={`Amounts are stored as integer minor units in ${currency}.`}
        >
          {categoriesQuery.isLoading ? (
            <Spinner label="Loading categories" />
          ) : (
            <form className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4" onSubmit={handleSubmit}>
              <SelectField
                label="Category"
                value={form.category_id}
                onChange={(event) =>
                  setForm({ ...form, category_id: event.target.value })
                }
                hint="Without a category, every expense in the currency counts."
              >
                <option value="">All expense categories</option>
                {categories.map((category) => (
                  <option key={category.id} value={category.id}>
                    {category.name}
                  </option>
                ))}
              </SelectField>
              <SelectField
                label="Period"
                value={form.period}
                onChange={(event) =>
                  setForm({ ...form, period: event.target.value as BudgetPeriod })
                }
              >
                <option value="week">Weekly</option>
                  <option value="month">Monthly</option>
                <option value="quarter">Quarterly</option>
                <option value="year">Yearly</option>
              </SelectField>
              <TextField
                label="Amount"
                inputMode="decimal"
                required
                placeholder="300.00"
                hint={`Decimal amount in ${currency}.`}
                value={form.amount}
                onChange={(event) => setForm({ ...form, amount: event.target.value })}
              />
              <TextField
                label="Currency"
                readOnly
                hint="Taken from your base currency."
                value={currency}
              />
              <label className="flex items-center gap-2 text-sm text-slate-800 pointer-coarse:min-h-11 sm:col-span-2">
                <input
                  type="checkbox"
                  className="h-6 w-6 shrink-0 rounded border-slate-300 text-teal-700"
                  checked={form.rollover}
                  onChange={(event) =>
                    setForm({ ...form, rollover: event.target.checked })
                  }
                />
                Roll over unused amounts
              </label>
              <div className="flex items-end">
                <Button type="submit" disabled={createMutation.isPending}>
                  {createMutation.isPending ? "Creating…" : "Create budget"}
                </Button>
              </div>

              <div className="space-y-2 sm:col-span-2 lg:col-span-4">
                <ErrorBanner
                  message={formError?.message ?? null}
                  requestId={formError?.requestId}
                />
              </div>
            </form>
          )}
        </Card>
      </div>
    </>
  );
}
