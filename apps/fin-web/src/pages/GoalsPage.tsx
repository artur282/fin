import { useMemo, useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import { ProgressBar } from "../components/ProgressBar";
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
import { formatDate } from "../lib/format";
import { DEFAULT_CURRENCY, formatMinor, parseAmountToMinor } from "../lib/money";
import { monthsUntil, progressPercent, requiredMonthlyMinor } from "../lib/progress";
import { queryKeys, useAccounts, useGoals } from "../lib/queries";
import type { Goal, GoalCreateInput } from "../lib/types";

const NO_ACCOUNT = "";

function todayIso(): string {
  const now = new Date();
  const month = String(now.getMonth() + 1).padStart(2, "0");
  const day = String(now.getDate()).padStart(2, "0");
  return `${now.getFullYear()}-${month}-${day}`;
}

function requirementText(goal: Goal): string {
  if (goal.progress_minor >= goal.target_minor) {
    return "Completed.";
  }
  if (monthsUntil(goal.target_date) === 0) {
    return "Target date passed.";
  }
  const required = requiredMonthlyMinor(
    goal.progress_minor,
    goal.target_minor,
    goal.target_date,
  );
  return `Save ${formatMinor(required, goal.currency)}/month to reach it by ${formatDate(goal.target_date)}.`;
}

export function GoalsPage() {
  const { user } = useAuth();
  const queryClient = useQueryClient();
  const baseCurrency = user?.base_currency ?? DEFAULT_CURRENCY;

  const goalsQuery = useGoals();
  const accountsQuery = useAccounts();
  const goals = goalsQuery.data ?? [];
  const accounts = accountsQuery.data ?? [];

  const accountNames = useMemo(
    () => new Map(accounts.map((account) => [account.id, account.name])),
    [accounts],
  );

  const [form, setForm] = useState({
    name: "",
    target: "",
    target_date: "",
    account_id: NO_ACCOUNT,
  });
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const selectedAccount = accounts.find((account) => account.id === form.account_id);
  const currency = selectedAccount?.currency ?? baseCurrency;

  const createMutation = useMutation({
    mutationFn: (input: GoalCreateInput) => api.createGoal(input),
    onSuccess: (goal) => {
      setForm({ name: "", target: "", target_date: "", account_id: NO_ACCOUNT });
      setFormError(null);
      setNotice(`Goal "${goal.name}" created.`);
      void queryClient.invalidateQueries({ queryKey: queryKeys.goals });
    },
    onError: (caught) => {
      setNotice(null);
      setFormError(describeError(caught));
    },
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteGoal,
    onSuccess: () => {
      setFormError(null);
      setNotice("Goal deleted.");
      void queryClient.invalidateQueries({ queryKey: queryKeys.goals });
    },
  });

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setFormError(null);
    setNotice(null);

    const name = form.name.trim();
    if (!name) {
      setFormError({ message: "Enter a goal name.", requestId: null });
      return;
    }
    if (!form.target_date) {
      setFormError({ message: "Choose a target date.", requestId: null });
      return;
    }
    if (form.target_date < todayIso()) {
      setFormError({ message: "Target date must not be in the past.", requestId: null });
      return;
    }

    let targetMinor: number;
    try {
      targetMinor = parseAmountToMinor(form.target, currency);
    } catch (caught) {
      setFormError(describeError(caught));
      return;
    }
    if (targetMinor <= 0) {
      setFormError({ message: "Target must be greater than zero.", requestId: null });
      return;
    }

    createMutation.mutate({
      name,
      target_minor: targetMinor,
      currency,
      target_date: form.target_date,
      account_id: form.account_id || null,
    });
  }

  function handleDelete(goal: Goal) {
    const confirmed = window.confirm(`Delete the goal "${goal.name}"?`);
    if (!confirmed) {
      return;
    }
    setNotice(null);
    deleteMutation.mutate(goal.id);
  }

  const queryError = goalsQuery.error ?? accountsQuery.error ?? null;
  const queryErrorInfo = queryError ? describeError(queryError) : null;
  const mutationErrorInfo = deleteMutation.error ? describeError(deleteMutation.error) : null;

  return (
    <>
      <PageHeader
        title="Goals"
        description="Progress is the live balance of the linked account, or zero when no account is linked."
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

      <div className="space-y-4">
        <Card
          title="Your goals"
          description="Targets are shown with the linked account progress reported by the API."
        >
          {goalsQuery.isPending ? (
            <Spinner label="Loading goals" />
          ) : goals.length === 0 ? (
            <EmptyState
              title="No goals yet"
              description="Create a savings goal below and link it to an account to track live progress."
            />
          ) : (
            <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
              {goals.map((goal) => {
                const linkedAccount = goal.account_id
                  ? (accountNames.get(goal.account_id) ?? "Unknown account")
                  : null;
                return (
                  <div key={goal.id} className="border-2 border-[#111] p-4">
                    <p className="truncate text-sm font-semibold text-slate-900">
                      {goal.name}
                    </p>
                    <div className="mt-3">
                      <ProgressBar
                        percent={progressPercent(goal.progress_minor, goal.target_minor)}
                        label={`${goal.name} progress`}
                      />
                    </div>
                    <p className="mt-2 text-sm text-slate-700">
                      <span className="font-semibold tabular-nums">
                        {formatMinor(
                          Math.min(goal.progress_minor, goal.target_minor),
                          goal.currency,
                        )}
                      </span>{" "}
                      of {formatMinor(goal.target_minor, goal.currency)}
                    </p>
                    {goal.progress_minor > goal.target_minor ? (
                      <p className="mt-0.5 text-xs text-slate-500">
                        Linked account balance:{" "}
                        {formatMinor(goal.progress_minor, goal.currency)}
                      </p>
                    ) : null}
                    <p className="mt-0.5 text-xs text-slate-500">
                      Target date {formatDate(goal.target_date)} ·{" "}
                      {linkedAccount ? `Linked to ${linkedAccount}` : "No linked account"}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-700">{requirementText(goal)}</p>
                    {typeof goal.required_monthly_minor === "number" && goal.required_monthly_minor > 0 ? (
                      <p className="mt-0.5 text-xs text-slate-500">
                        Priority {goal.priority ?? 100} · Required{" "}
                        {formatMinor(goal.required_monthly_minor, goal.currency)}/month ·{" "}
                        {goal.months_left ?? 0} months left
                      </p>
                    ) : null}
                    {typeof goal.buffer_minor === "number" && goal.buffer_minor > 0 ? (
                      <p className="mt-0.5 text-xs text-slate-500">
                        Buffer over target: {formatMinor(goal.buffer_minor, goal.currency)}
                      </p>
                    ) : null}
                    <div className="mt-3">
                      <Button
                        variant="danger"
                        onClick={() => handleDelete(goal)}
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

        <Card title="Create goal" description="Targets are stored as integer minor units.">
          <form className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" onSubmit={handleSubmit}>
            <TextField
              label="Name"
              required
              maxLength={120}
              value={form.name}
              onChange={(event) => setForm({ ...form, name: event.target.value })}
            />
            <TextField
              label="Target amount"
              inputMode="decimal"
              required
              placeholder="1500.00"
              hint={`Decimal amount in ${currency}.`}
              value={form.target}
              onChange={(event) => setForm({ ...form, target: event.target.value })}
            />
            <TextField
              label="Target date"
              type="date"
              required
              value={form.target_date}
              onChange={(event) => setForm({ ...form, target_date: event.target.value })}
            />
            <SelectField
              label="Linked account"
              value={form.account_id}
              onChange={(event) => setForm({ ...form, account_id: event.target.value })}
              hint="Progress uses this account balance; without one it stays at zero."
            >
              <option value={NO_ACCOUNT}>No linked account</option>
              {accounts.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name} ({account.currency})
                </option>
              ))}
            </SelectField>
            <TextField
              label="Currency"
              readOnly
              hint="Taken from the linked account, or your base currency."
              value={currency}
            />
            <div className="flex items-end">
              <Button type="submit" disabled={createMutation.isPending}>
                {createMutation.isPending ? "Creating…" : "Create goal"}
              </Button>
            </div>

            <div className="space-y-2 sm:col-span-2 lg:col-span-3">
              <ErrorBanner
                message={formError?.message ?? null}
                requestId={formError?.requestId}
              />
            </div>
          </form>
        </Card>
      </div>
    </>
  );
}
