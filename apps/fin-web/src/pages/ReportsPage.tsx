import { useState } from "react";
import { useMutation } from "@tanstack/react-query";

import { ProgressBar } from "../components/ProgressBar";
import {
  Badge,
  Button,
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  Spinner,
  TextField,
} from "../components/ui";
import { api, describeError } from "../lib/api";
import { useAuth } from "../lib/auth";
import { describeAppliedRate } from "../lib/fx";
import { t } from "../lib/i18n";
import { DEFAULT_CURRENCY, formatMinor, isValidCurrencyCode, normalizeCurrency } from "../lib/money";
import { useAnomalies, useMonthlyReport } from "../lib/queries";
import { currentMonthIso, monthLabel } from "../lib/reports";
import type { BudgetAlert, BudgetStatus, MonthlyReport } from "../lib/types";

const PERIOD_LABELS: Record<string, string> = {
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

function hasActivity(report: MonthlyReport): boolean {
  return (
    report.income_minor !== 0 ||
    report.expenses_minor !== 0 ||
    report.top_categories.length > 0 ||
    report.top_counterparties.length > 0
  );
}

function BudgetVariance({ items }: { items: BudgetStatus[] }) {
  if (items.length === 0) {
    return (
      <EmptyState
        title="No budgets cover this month"
        description="Create a budget to compare its window spending against the limit."
      />
    );
  }

  return (
    <ul className="divide-y divide-slate-100">
      {items.map((status) => {
        const name = status.category_name ?? "All expense categories";
        return (
          <li key={status.budget_id} className="py-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="min-w-0">
                <p className="truncate text-sm font-medium text-slate-900">{name}</p>
                <p className="text-xs text-slate-500">
                  {periodLabel(status.period)} · {status.percent}% used ·{" "}
                  {formatMinor(status.remaining_minor, status.currency)} remaining
                </p>
              </div>
              <Badge tone={alertTone(status.alert)}>{ALERT_LABELS[status.alert]}</Badge>
            </div>
            <div className="mt-2">
              <ProgressBar
                percent={status.percent}
                tone={barTone(status.alert)}
                label={`${name} budget usage`}
              />
            </div>
            <p className="mt-1 text-xs text-slate-600">
              {formatMinor(status.spent_minor, status.currency)} of{" "}
              {formatMinor(status.amount_minor, status.currency)}
            </p>
          </li>
        );
      })}
    </ul>
  );
}

export function ReportsPage() {
  const { user, mode } = useAuth();
  const localMode = mode === "local";
  const baseCurrency = user?.base_currency ?? DEFAULT_CURRENCY;
  const [month, setMonth] = useState(currentMonthIso());
  const [currency, setCurrency] = useState(baseCurrency);
  const normalizedCurrency = normalizeCurrency(currency);
  const currencyInvalid =
    normalizedCurrency.length > 0 && !isValidCurrencyCode(normalizedCurrency);
  const activeCurrency = currencyInvalid
    ? baseCurrency
    : normalizedCurrency || baseCurrency;
  const reportQuery = useMonthlyReport(month, activeCurrency, !currencyInvalid);
  const anomaliesQuery = useAnomalies(false, !localMode);
  const [explainAnomalies, setExplainAnomalies] = useState(false);
  const explainedQuery = useAnomalies(explainAnomalies, !localMode);
  const summaryMutation = useMutation({
    mutationFn: (input: { month: string; currency: string }) => api.aiSummary(input),
  });
  const report = reportQuery.data;
  const errorInfo = reportQuery.error ? describeError(reportQuery.error) : null;
  const anomalies = anomaliesQuery.data?.anomalies ?? [];
  const explainedError =
    explainAnomalies && explainedQuery.error ? describeError(explainedQuery.error) : null;
  const aiSummary = explainAnomalies ? (explainedQuery.data?.ai_summary ?? null) : null;

  return (
    <>
      <PageHeader
        title="Monthly report"
        description="Income, expenses and budget variance computed from real transactions, converted with FX rates when a rate applies."
        actions={
          <div className="flex flex-wrap items-end gap-3">
            <div className="w-56">
              <TextField
                label="Month"
                type="month"
                value={month}
                onChange={(event) => setMonth(event.target.value || currentMonthIso())}
              />
            </div>
            <div className="w-28">
              <TextField
                label="Currency"
                maxLength={3}
                autoComplete="off"
                spellCheck={false}
                value={currency}
                error={
                  currencyInvalid
                    ? "Currency must be a 3-10 character uppercase code"
                    : undefined
                }
                onChange={(event) => setCurrency(event.target.value.toUpperCase())}
              />
            </div>
          </div>
        }
      />

      {errorInfo ? (
        <div className="mb-4">
          <ErrorBanner message={errorInfo.message} requestId={errorInfo.requestId} />
        </div>
      ) : null}

      <div className="mb-4">
        <Card
          title="Monthly summary"
          description="Deterministic key points from real transactions, plus an optional AI narrative when a provider is configured."
        >
          <div className="flex flex-wrap items-center gap-3">
            <Button
              type="button"
              onClick={() => summaryMutation.mutate({ month, currency: activeCurrency })}
              disabled={summaryMutation.isPending || currencyInvalid}
            >
              {summaryMutation.isPending ? "Summarizing…" : "Generate summary"}
            </Button>
            {summaryMutation.isPending ? <Spinner label="Generating summary" /> : null}
          </div>
          {summaryMutation.error ? (
            <div className="mt-3">
              <ErrorBanner message={describeError(summaryMutation.error).message} />
            </div>
          ) : null}
          {summaryMutation.data ? (
            <div className="mt-3 space-y-2">
              <p className="text-sm leading-6 text-slate-900">
                {summaryMutation.data.narrative}
              </p>
              <ul className="list-disc space-y-1 pl-5 text-sm text-slate-700">
                {summaryMutation.data.key_points.map((point) => (
                  <li key={point}>{point}</li>
                ))}
              </ul>
              <p className="text-xs text-slate-500">
                Generated by {summaryMutation.data.generated_by}
                {summaryMutation.data.provider
                  ? ` (${summaryMutation.data.provider} / ${summaryMutation.data.model})`
                  : ""}
                .
              </p>
            </div>
          ) : null}
        </Card>
      </div>

      <div className="mb-4">
        <Card
          title="Anomalies"
          description={
            localMode
              ? "Anomalies are not available in a device-only profile yet."
              : (anomaliesQuery.data?.summary ??
                "Possible duplicates, unusual expenses and subscription price changes.")
          }
          actions={
            !localMode && anomalies.length > 0 ? (
              <Button
                type="button"
                variant="secondary"
                onClick={() => {
                  if (explainAnomalies) {
                    void explainedQuery.refetch();
                  } else {
                    setExplainAnomalies(true);
                  }
                }}
                disabled={explainAnomalies && explainedQuery.isFetching}
              >
                {explainAnomalies && explainedQuery.isFetching
                  ? "Explaining…"
                  : "Explain with AI"}
              </Button>
            ) : null
          }
        >
          {localMode ? null : anomaliesQuery.isPending ? (
            <Spinner label="Checking anomalies" />
          ) : anomalies.length === 0 ? null : (
            <ul className="divide-y divide-slate-100">
              {anomalies.map((anomaly) => (
                <li key={anomaly.id} className="py-2">
                  <div className="flex items-center gap-2">
                    <Badge tone="warning">{anomaly.title}</Badge>
                    {anomaly.date ? (
                      <span className="text-xs text-slate-500">{anomaly.date}</span>
                    ) : null}
                  </div>
                  <p className="mt-1 text-sm text-slate-700">{anomaly.detail}</p>
                </li>
              ))}
            </ul>
          )}
          {explainAnomalies && explainedQuery.isFetching ? (
            <div className="mt-3">
              <Spinner label="Explaining anomalies" />
            </div>
          ) : null}
          {explainedError ? (
            <div className="mt-3">
              <ErrorBanner
                message={explainedError.message}
                requestId={explainedError.requestId}
              />
            </div>
          ) : null}
          {aiSummary ? (
            <div className="mt-3 border-t-2 border-[#111] pt-3">
              <p className="text-xs font-bold uppercase tracking-[0.1em] text-[#5f5f5f]">
                AI explanation
              </p>
              <p className="mt-1 text-sm text-slate-700">{aiSummary}</p>
            </div>
          ) : null}
        </Card>
      </div>

      {reportQuery.isPending ? <Spinner label="Loading report" /> : null}

      {report ? (
        <div className="space-y-4">
          {hasActivity(report) ? (
            <>
              <div className="grid gap-4 sm:grid-cols-3">
                <Card title="Income">
                  <p className="text-2xl font-semibold tabular-nums text-[#0a6b3d]">
                    {formatMinor(report.income_minor, report.currency)}
                  </p>
                </Card>
                <Card title="Expenses">
                  <p className="text-2xl font-semibold tabular-nums text-red-700">
                    {formatMinor(report.expenses_minor, report.currency)}
                  </p>
                </Card>
                <Card title="Net">
                  <p
                    className={`text-2xl font-semibold tabular-nums ${
                      report.net_minor < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]"
                    }`}
                  >
                    {formatMinor(report.net_minor, report.currency)}
                  </p>
                </Card>
              </div>

              <div className="grid items-start gap-4 lg:grid-cols-2">
                <Card
                  title="Top expense categories"
                  description="The five largest expense categories in this month."
                >
                  {report.top_categories.length === 0 ? (
                    <EmptyState
                      title="No categorized expenses"
                      description="No expense categories had transactions in this month."
                    />
                  ) : (
                    <div className="overflow-x-auto">
                      <table className="min-w-full divide-y divide-slate-200 text-sm">
                        <caption className="sr-only">
                          {t(`Top expense categories for ${monthLabel(report.month)}`)}
                        </caption>
                        <thead>
                          <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
                            <th scope="col" className="py-2 pr-4">
                              Category
                            </th>
                            <th scope="col" className="py-2 text-right">
                              Amount
                            </th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-100">
                          {report.top_categories.map((category, index) => (
                            <tr key={`${category.category_id ?? "none"}-${index}`}>
                              <td className="py-2 pr-4 text-slate-800">{t(category.name)}</td>
                              <td className="py-2 text-right font-medium tabular-nums text-slate-900">
                                {formatMinor(category.amount_minor, report.currency)}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </Card>

                <Card
                  title="Top counterparts"
                  description="The five largest expense counterparties in this month."
                >
                  {report.top_counterparties.length === 0 ? (
                    <EmptyState
                      title="No expense counterparts"
                      description="No expense transactions had a counterparty in this month."
                    />
                  ) : (
                    <div className="overflow-x-auto">
                      <table className="min-w-full divide-y divide-slate-200 text-sm">
                        <caption className="sr-only">
                          {t(`Top expense counterparts for ${monthLabel(report.month)}`)}
                        </caption>
                        <thead>
                          <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
                            <th scope="col" className="py-2 pr-4">
                              Counterparty
                            </th>
                            <th scope="col" className="py-2 text-right">
                              Amount
                            </th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-100">
                          {report.top_counterparties.map((item) => (
                            <tr key={item.counterparty}>
                              <td className="py-2 pr-4 text-slate-800">
                                {item.counterparty}
                              </td>
                              <td className="py-2 text-right font-medium tabular-nums text-slate-900">
                                {formatMinor(item.amount_minor, report.currency)}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </Card>
              </div>
            </>
          ) : (
            <Card>
              <EmptyState
                title={t(`No transactions in ${monthLabel(report.month)}`)}
                description={`Nothing was recorded in ${report.currency} this month. Reports only contain real transactions; nothing is estimated.`}
              />
            </Card>
          )}

          <div className="grid items-start gap-4 lg:grid-cols-2">
            <Card
              title="Subscriptions"
              description="Active subscriptions and their normalized monthly cost."
            >
              {report.subscriptions.count === 0 ? (
                <EmptyState
                  title="No active subscriptions"
                  description="Detected or confirmed subscriptions appear here after detection."
                />
              ) : (
                <dl className="grid gap-4 sm:grid-cols-2">
                  <div>
                    <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                      Active subscriptions
                    </dt>
                    <dd className="mt-1 text-2xl font-semibold tabular-nums text-slate-900">
                      {report.subscriptions.count}
                    </dd>
                  </div>
                  <div>
                    <dt className="text-xs font-medium uppercase tracking-wide text-slate-500">
                      Monthly total
                    </dt>
                    <dd className="mt-1 text-2xl font-semibold tabular-nums text-slate-900">
                      {formatMinor(report.subscriptions.monthly_minor, report.currency)}
                    </dd>
                  </div>
                </dl>
              )}
            </Card>

            <Card
              title="Budget variance"
              description="Spending against each budget window that covers this month."
            >
              <BudgetVariance items={report.budget_variance} />
            </Card>
          </div>

          <Card title="Currency note">
            <p className="text-sm text-slate-700">{report.note}</p>
            <div className="mt-2 space-y-1 text-xs text-slate-600">
              <p>{t(`Converted transactions: ${report.converted_transactions}`)}</p>
              <p>{t(`Excluded transactions: ${report.excluded_transactions}`)}</p>
            </div>
            {report.applied_rates.length > 0 ? (
              <div className="mt-3 border-t-2 border-[#111] pt-2">
                <p className="text-xs font-medium uppercase tracking-wide text-slate-500">
                  Applied FX rates
                </p>
                <ul className="mt-1 space-y-1 text-xs text-slate-700">
                  {report.applied_rates.map((rate, index) => (
                    <li
                      key={`${rate.from_currency}-${rate.to_currency}-${rate.rate_date}-${rate.reciprocal}-${index}`}
                    >
                      {describeAppliedRate(rate)}
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
          </Card>
        </div>
      ) : null}
    </>
  );
}
