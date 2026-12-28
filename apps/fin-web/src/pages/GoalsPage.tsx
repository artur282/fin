import { useMemo, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";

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
import { t } from "../lib/i18n";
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
    return t("Completed.");
  }
  const monthsLeft = typeof goal.months_left === "number" ? goal.months_left : null;
  const required =
    typeof goal.required_monthly_minor === "number" ? goal.required_monthly_minor : null;
  if (monthsLeft !== null) {
    if (monthsLeft <= 0) {
      return t("Target date passed.");
    }
    if (required !== null) {
      return t(
        `Save ${formatMinor(required, goal.currency)}/month to reach it by ${formatDate(goal.target_date)}.`,
      );
    }
  }
  if (monthsUntil(goal.target_date) === 0) {
    return t("Target date passed.");
  }
  const fallback = requiredMonthlyMinor(
    goal.progress_minor,
    goal.target_minor,
    goal.target_date,
  );
  return t(
    `Save ${formatMinor(fallback, goal.currency)}/month to reach it by ${formatDate(goal.target_date)}.`,
  );
}


function GoalMilestones({ goal }: { goal: Goal }) {
  const { mode } = useAuth();
  if (mode === "local") {
    return (
      <div className="mt-3 border-t-2 border-slate-200 pt-3">
        <p className="text-[10px] font-bold uppercase tracking-[0.06em] text-slate-500">
          Milestones
        </p>
        <p className="mt-1 text-xs text-slate-500">
          Milestones are not available in a device-only profile yet.
        </p>
      </div>
    );
  }
  return <ServerGoalMilestones goal={goal} />;
}

function ServerGoalMilestones({ goal }: { goal: Goal }) {
  const queryClient = useQueryClient();
  const [name, setName] = useState("");
  const [target, setTarget] = useState("");
  const [targetDate, setTargetDate] = useState("");
  const [error, setError] = useState<string | null>(null);
  const key = ["goalMilestones", goal.id] as const;
  const milestonesQuery = useQuery({ queryKey: key, queryFn: () => api.goalMilestones(goal.id) });
  const milestones = milestonesQuery.data ?? [];
  const addMutation = useMutation({
    mutationFn: (input: { name: string; target_minor: number; target_date?: string | null }) =>
      api.createGoalMilestone(goal.id, input),
    onSuccess: () => {
      setName("");
      setTarget("");
      setTargetDate("");
      setError(null);
      void queryClient.invalidateQueries({ queryKey: key });
    },
    onError: (caught) => setError(describeError(caught).message),
  });
  const deleteMutation = useMutation({
    mutationFn: (milestoneId: string) => api.deleteGoalMilestone(goal.id, milestoneId),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: key }),
  });

  function handleAdd(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    const trimmed = name.trim();
    if (!trimmed) {
      setError("Enter a milestone name.");
      return;
    }
    let targetMinor: number;
    try {
      targetMinor = parseAmountToMinor(target, goal.currency);
    } catch (caught) {
      setError(describeError(caught).message);
      return;
    }
    if (targetMinor <= 0) {
      setError("Milestone target must be greater than zero.");
      return;
    }
    if (targetDate && targetDate < todayIso()) {
      setError("Milestone date must not be in the past.");
      return;
    }
    addMutation.mutate({ name: trimmed, target_minor: targetMinor, target_date: targetDate || null });
  }

  return (
    <div className="mt-3 border-t-2 border-slate-200 pt-3">
      <p className="text-[10px] font-bold uppercase tracking-[0.06em] text-slate-500">
        Milestones
      </p>
      {milestonesQuery.isPending ? (
        <p className="mt-1 text-xs text-slate-500">Loading milestones…</p>
      ) : milestones.length === 0 ? (
        <p className="mt-1 text-xs text-slate-500">No milestones yet.</p>
      ) : (
        <ul className="mt-2 space-y-1">
          {milestones.map((milestone) => (
            <li
              key={milestone.id}
              className="flex items-center justify-between gap-2 text-xs text-slate-700"
            >
              <span>
                {milestone.reached ? "✓ " : ""}
                {milestone.name} · {formatMinor(milestone.target_minor, goal.currency)}
                {milestone.target_date ? ` · ${formatDate(milestone.target_date)}` : ""}
                {milestone.reached ? " · Reached" : ""}
              </span>
              <button
                type="button"
                className="text-xs underline"
                onClick={() => deleteMutation.mutate(milestone.id)}
                disabled={deleteMutation.isPending}
              >
                Delete
              </button>
            </li>
          ))}
        </ul>
      )}
      <form className="mt-2 grid gap-2 sm:grid-cols-4" onSubmit={handleAdd}>
        <TextField
          label={`Milestone name (${goal.name})`}
          value={name}
          onChange={(event) => setName(event.target.value)}
        />
        <TextField
          label={`Milestone target (${goal.name})`}
          inputMode="decimal"
          hint={`Amount in ${goal.currency}.`}
          value={target}
          onChange={(event) => setTarget(event.target.value)}
        />
        <TextField
          label={`Milestone date (${goal.name})`}
          type="date"
          value={targetDate}
          onChange={(event) => setTargetDate(event.target.value)}
        />
        <div className="flex items-end">
          <Button type="submit" disabled={addMutation.isPending}>
            {addMutation.isPending ? "Adding…" : "Add milestone"}
          </Button>
        </div>
        {error ? (
          <p role="alert" className="text-xs text-[#c7261b] sm:col-span-4">
            {error}
          </p>
        ) : null}
      </form>
    </div>
  );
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
    priority: "100",
  });
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const selectedAccount = accounts.find((account) => account.id === form.account_id);
  const currency = selectedAccount?.currency ?? baseCurrency;

  const createMutation = useMutation({
    mutationFn: (input: GoalCreateInput) => api.createGoal(input),
    onSuccess: (goal) => {
      setForm({ name: "", target: "", target_date: "", account_id: NO_ACCOUNT, priority: "100" });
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

    const priority = Number(form.priority);
    if (!Number.isInteger(priority) || priority < 0) {
      setFormError({ message: "Priority must be a non-negative whole number.", requestId: null });
      return;
    }

    createMutation.mutate({
      name,
      target_minor: targetMinor,
      currency,
      target_date: form.target_date,
      account_id: form.account_id || null,
      priority,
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
                      {t(
                        `Target date ${formatDate(goal.target_date)} · ${linkedAccount ? `Linked to ${linkedAccount}` : "No linked account"}`,
                      )}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-700">{requirementText(goal)}</p>
                    {typeof goal.required_monthly_minor === "number" && goal.required_monthly_minor > 0 ? (
                      <p className="mt-0.5 text-xs text-slate-500">
                        {t(
                          `Priority ${goal.priority ?? 100} · Required ${formatMinor(goal.required_monthly_minor, goal.currency)}/month · ${goal.months_left ?? 0} ${(goal.months_left ?? 0) === 1 ? "month" : "months"} left`,
                        )}
                      </p>
                    ) : null}
                    {typeof goal.buffer_minor === "number" && goal.buffer_minor > 0 ? (
                      <p className="mt-0.5 text-xs text-slate-500">
                        {t(
                          `Buffer over target: ${formatMinor(goal.buffer_minor, goal.currency)}`,
                        )}
                      </p>
                    ) : null}
                    <GoalMilestones goal={goal} />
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
            <TextField
              label="Priority"
              inputMode="numeric"
              hint="Lower runs first (default 100)."
              value={form.priority}
              onChange={(event) => setForm({ ...form, priority: event.target.value })}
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
