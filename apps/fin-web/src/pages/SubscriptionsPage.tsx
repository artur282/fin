import { useState, type FormEvent } from "react";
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
import { formatDate, todayIsoDate } from "../lib/format";
import { t } from "../lib/i18n";
import {
  DEFAULT_CURRENCY,
  formatMinor,
  isValidCurrencyCode,
  minorToDecimalString,
  normalizeCurrency,
  parseAmountToMinor,
} from "../lib/money";
import { queryKeys, useSubscriptions } from "../lib/queries";
import { annualEquivalentMinor, monthlyEquivalentMinor } from "../lib/subscriptions";
import type {
  Subscription,
  SubscriptionCadence,
  SubscriptionCreateInput,
  SubscriptionDirection,
  SubscriptionStatus,
} from "../lib/types";

const CADENCE_LABELS: Record<string, string> = {
  weekly: "Weekly",
  monthly: "Monthly",
  quarterly: "Quarterly",
  yearly: "Yearly",
};

const STATUS_TONES: Record<string, "neutral" | "warning" | "success"> = {
  detected: "warning",
  confirmed: "success",
  ignored: "neutral",
  cancelled: "neutral",
};

function cadenceLabel(cadence: string): string {
  return CADENCE_LABELS[cadence] ?? cadence;
}

function statusLabel(status: string): string {
  return status === "" ? status : status.charAt(0).toUpperCase() + status.slice(1);
}

function statusTone(status: string): "neutral" | "warning" | "success" {
  return STATUS_TONES[status] ?? "neutral";
}

function directionOf(subscription: Subscription): SubscriptionDirection {
  return subscription.direction === "income" ? "income" : "expense";
}

interface RecurringForm {
  direction: SubscriptionDirection;
  merchant: string;
  amount: string;
  currency: string;
  cadence: SubscriptionCadence;
  next_renewal: string;
}

export function SubscriptionsPage() {
  const { user, mode } = useAuth();
  const localMode = mode === "local";
  const baseCurrency = (() => {
    const candidate = normalizeCurrency(user?.base_currency ?? DEFAULT_CURRENCY);
    return isValidCurrencyCode(candidate) ? candidate : DEFAULT_CURRENCY;
  })();
  const queryClient = useQueryClient();
  const subscriptionsQuery = useSubscriptions();
  const subscriptions = subscriptionsQuery.data ?? [];

  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<RecurringForm>({
    direction: "expense",
    merchant: "",
    amount: "",
    currency: baseCurrency,
    cadence: "monthly",
    next_renewal: todayIsoDate(),
  });
  const [formError, setFormError] = useState<ErrorInfo | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  function resetForm() {
    setEditingId(null);
    setFormError(null);
    setForm({
      direction: "expense",
      merchant: "",
      amount: "",
      currency: baseCurrency,
      cadence: "monthly",
      next_renewal: todayIsoDate(),
    });
  }

  const detectMutation = useMutation({
    mutationFn: api.detectSubscriptions,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.subscriptions });
    },
  });

  const saveMutation = useMutation({
    mutationFn: (variables: { id: string | null; input: SubscriptionCreateInput }) =>
      variables.id === null
        ? api.createSubscription(variables.input)
        : api.updateSubscription(variables.id, variables.input),
    onSuccess: (saved) => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.subscriptions });
      setNotice(
        directionOf(saved) === "income"
          ? `Saved recurring income "${saved.merchant}".`
          : `Saved recurring expense "${saved.merchant}".`,
      );
      resetForm();
    },
    onError: (caught) => {
      setFormError(describeError(caught));
    },
  });

  const statusMutation = useMutation({
    mutationFn: ({ id, status }: { id: string; status: SubscriptionStatus }) =>
      api.updateSubscription(id, { status }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.subscriptions });
    },
  });

  const deleteMutation = useMutation({
    mutationFn: api.deleteSubscription,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.subscriptions });
    },
  });

  function startEdit(subscription: Subscription) {
    setNotice(null);
    setFormError(null);
    setEditingId(subscription.id);
    setForm({
      direction: directionOf(subscription),
      merchant: subscription.merchant,
      amount: minorToDecimalString(subscription.amount_minor, subscription.currency),
      currency: subscription.currency,
      cadence: (subscription.cadence as SubscriptionCadence) || "monthly",
      next_renewal: subscription.next_renewal,
    });
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setNotice(null);
    setFormError(null);
    const merchant = form.merchant.trim();
    if (merchant === "") {
      setFormError({ message: "Enter a merchant or name.", requestId: null });
      return;
    }
    const currency = normalizeCurrency(form.currency);
    if (!isValidCurrencyCode(currency)) {
      setFormError({ message: "Currency must be a 3-10 character uppercase code.", requestId: null });
      return;
    }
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
    if (!form.next_renewal) {
      setFormError({ message: "Choose a next renewal date.", requestId: null });
      return;
    }
    saveMutation.mutate({
      id: editingId,
      input: {
        merchant,
        amount_minor: amountMinor,
        currency,
        cadence: form.cadence,
        next_renewal: form.next_renewal,
        status: "confirmed",
        confidence: 100,
        direction: form.direction,
      },
    });
  }

  function handleDelete(subscription: Subscription) {
    const confirmed = window.confirm(
      `Delete the subscription "${subscription.merchant}"? Detected data can be re-created by running detection again.`,
    );
    if (!confirmed) {
      return;
    }
    deleteMutation.mutate(subscription.id);
  }

  const queryError = subscriptionsQuery.error;
  const queryErrorInfo = queryError ? describeError(queryError) : null;
  const actionError =
    detectMutation.error ?? statusMutation.error ?? deleteMutation.error ?? null;
  const actionErrorInfo = actionError ? describeError(actionError) : null;
  const actionsPending = statusMutation.isPending || deleteMutation.isPending;

  return (
    <>
      <PageHeader
        title="Subscriptions"
        description="Recurring expenses and recurring income: subscriptions detected from repeated charges or added by hand."
        actions={
          localMode ? undefined : (
            <Button
              onClick={() => detectMutation.mutate()}
              disabled={detectMutation.isPending}
            >
              {detectMutation.isPending ? "Detecting…" : "Detect subscriptions"}
            </Button>
          )
        }
      />

      {localMode ? (
        <div className="mb-4">
          <Card
            title="Local profile"
            description="Subscription detection is not available in a device-only profile yet."
          >
            <p className="text-sm text-slate-600">
              Add recurring expenses and recurring income by hand below; they work without a
              server and stay in sync if you connect one later.
            </p>
          </Card>
        </div>
      ) : null}

      {queryErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={queryErrorInfo.message}
            requestId={queryErrorInfo.requestId}
          />
        </div>
      ) : null}

      {actionErrorInfo ? (
        <div className="mb-4">
          <ErrorBanner
            message={actionErrorInfo.message}
            requestId={actionErrorInfo.requestId}
          />
        </div>
      ) : null}

      {detectMutation.data ? (
        <p
          role="status"
          className="mb-4 border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
        >
          {t(
            `Detected ${detectMutation.data.detected} new, updated ${detectMutation.data.updated}, skipped ${detectMutation.data.skipped}.`,
          )}
        </p>
      ) : null}

      <Card
        title="Tracked subscriptions"
        description="Ordered by next renewal date. Confidence is matched rows over total rows."
      >
        {subscriptionsQuery.isPending ? (
          <Spinner label="Loading subscriptions" />
        ) : subscriptions.length === 0 ? (
          <EmptyState
            title="No recurring items yet"
            description="Detection needs at least three expenses from the same merchant and currency. You can also add a recurring expense or income by hand below."
          />
        ) : (
          <ul className="grid gap-3 sm:grid-cols-2">
            {subscriptions.map((subscription) => (
              <li
                key={subscription.id}
                className="border-2 border-[#111] p-4"
              >
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0">
                    <p className="truncate text-sm font-semibold text-slate-900">
                      {subscription.merchant}
                    </p>
                    <p className="mt-0.5 text-sm text-slate-600">
                      {cadenceLabel(subscription.cadence)} ·{" "}
                      {formatMinor(subscription.amount_minor, subscription.currency)}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {t(
                        `≈ ${formatMinor(
                          Math.round(
                            monthlyEquivalentMinor(
                              subscription.amount_minor,
                              subscription.cadence,
                            ),
                          ),
                          subscription.currency,
                        )}/month · ${formatMinor(
                          annualEquivalentMinor(
                            subscription.amount_minor,
                            subscription.cadence,
                          ),
                          subscription.currency,
                        )}/year`,
                      )}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {t(
                        `Next renewal ${formatDate(subscription.next_renewal)} · Confidence ${subscription.confidence}%`,
                      )}
                    </p>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <Badge tone={directionOf(subscription) === "income" ? "success" : "neutral"}>
                      {directionOf(subscription) === "income"
                        ? "Recurring income"
                        : "Recurring expense"}
                    </Badge>
                    <Badge tone={statusTone(subscription.status)}>
                      {statusLabel(subscription.status)}
                    </Badge>
                  </div>
                </div>

                <div className="mt-3 flex flex-wrap gap-2">
                  <Button
                    variant="secondary"
                    onClick={() => startEdit(subscription)}
                  >
                    Edit
                  </Button>
                  <Button
                    variant="secondary"
                    onClick={() =>
                      statusMutation.mutate({ id: subscription.id, status: "confirmed" })
                    }
                    disabled={actionsPending || subscription.status === "confirmed"}
                  >
                    Confirm
                  </Button>
                  <Button
                    variant="secondary"
                    onClick={() =>
                      statusMutation.mutate({ id: subscription.id, status: "ignored" })
                    }
                    disabled={actionsPending || subscription.status === "ignored"}
                  >
                    Ignore
                  </Button>
                  <Button
                    variant="secondary"
                    onClick={() =>
                      statusMutation.mutate({ id: subscription.id, status: "cancelled" })
                    }
                    disabled={actionsPending || subscription.status === "cancelled"}
                  >
                    Cancel
                  </Button>
                  <Button
                    variant="danger"
                    onClick={() => handleDelete(subscription)}
                    disabled={actionsPending}
                  >
                    Delete
                  </Button>
                </div>
              </li>
            ))}
          </ul>
        )}
      </Card>

      <div id="add-recurring" className="mt-4 scroll-mt-24">
        <Card
          title={editingId === null ? "Add recurring item" : "Edit recurring item"}
          description="Recurring expenses, subscriptions and recurring income work in local and server profiles."
        >
          <form className="grid gap-3 sm:grid-cols-2" onSubmit={handleSubmit}>
            <SelectField
              label="Direction"
              value={form.direction}
              onChange={(event) =>
                setForm({ ...form, direction: event.target.value as SubscriptionDirection })
              }
            >
              <option value="expense">{t("Expense")}</option>
              <option value="income">{t("Income")}</option>
            </SelectField>
            <TextField
              label="Merchant or name"
              required
              value={form.merchant}
              onChange={(event) => setForm({ ...form, merchant: event.target.value })}
            />
            <TextField
              label="Amount"
              inputMode="decimal"
              required
              value={form.amount}
              onChange={(event) => setForm({ ...form, amount: event.target.value })}
              hint="Positive amount in the chosen currency."
            />
            <TextField
              label="Currency"
              required
              value={form.currency}
              onChange={(event) => setForm({ ...form, currency: event.target.value })}
              hint="3-10 character code, for example USD or USDC."
            />
            <SelectField
              label="Cadence"
              value={form.cadence}
              onChange={(event) =>
                setForm({ ...form, cadence: event.target.value as SubscriptionCadence })
              }
            >
              <option value="weekly">{t("Weekly")}</option>
              <option value="monthly">{t("Monthly")}</option>
              <option value="quarterly">{t("Quarterly")}</option>
              <option value="yearly">{t("Yearly")}</option>
            </SelectField>
            <TextField
              label="Next renewal"
              type="date"
              required
              value={form.next_renewal}
              onChange={(event) => setForm({ ...form, next_renewal: event.target.value })}
            />
            <div className="space-y-2 sm:col-span-2">
              {formError ? (
                <ErrorBanner message={formError.message} requestId={formError.requestId} />
              ) : null}
              {notice ? (
                <p
                  role="status"
                  className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
                >
                  {notice}
                </p>
              ) : null}
              <div className="flex flex-wrap gap-2">
                <Button type="submit" disabled={saveMutation.isPending}>
                  {saveMutation.isPending
                    ? "Saving…"
                    : editingId === null
                      ? "Add recurring item"
                      : "Save changes"}
                </Button>
                {editingId !== null ? (
                  <Button type="button" variant="secondary" onClick={resetForm}>
                    Cancel
                  </Button>
                ) : null}
              </div>
            </div>
          </form>
        </Card>
      </div>
    </>
  );
}
