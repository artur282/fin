import { useMutation, useQueryClient } from "@tanstack/react-query";

import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  Spinner,
} from "../components/ui";
import { api, describeError } from "../lib/api";
import { formatDate } from "../lib/format";
import { t } from "../lib/i18n";
import { formatMinor } from "../lib/money";
import { queryKeys, useSubscriptions } from "../lib/queries";
import { annualEquivalentMinor, monthlyEquivalentMinor } from "../lib/subscriptions";
import type { Subscription, SubscriptionStatus } from "../lib/types";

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

export function SubscriptionsPage() {
  const queryClient = useQueryClient();
  const subscriptionsQuery = useSubscriptions();
  const subscriptions = subscriptionsQuery.data ?? [];

  const detectMutation = useMutation({
    mutationFn: api.detectSubscriptions,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.subscriptions });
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
        description="Recurring expenses detected from repeated charges in the same merchant and currency."
        actions={
          <Button
            onClick={() => detectMutation.mutate()}
            disabled={detectMutation.isPending}
          >
            {detectMutation.isPending ? "Detecting…" : "Detect subscriptions"}
          </Button>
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
            title="No subscriptions detected"
            description="Detection needs at least three expenses from the same merchant and currency. Add transactions, then run detection."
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
                      ≈{" "}
                      {formatMinor(
                        Math.round(
                          monthlyEquivalentMinor(
                            subscription.amount_minor,
                            subscription.cadence,
                          ),
                        ),
                        subscription.currency,
                      )}
                      /month ·{" "}
                      {formatMinor(
                        annualEquivalentMinor(
                          subscription.amount_minor,
                          subscription.cadence,
                        ),
                        subscription.currency,
                      )}
                      /year
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      Next renewal {formatDate(subscription.next_renewal)} · Confidence{" "}
                      {subscription.confidence}%
                    </p>
                  </div>
                  <Badge tone={statusTone(subscription.status)}>
                    {statusLabel(subscription.status)}
                  </Badge>
                </div>

                <div className="mt-3 flex flex-wrap gap-2">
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
    </>
  );
}
