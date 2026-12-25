import { lazy, Suspense, useState } from "react";

import {
  Card,
  EmptyState,
  ErrorBanner,
  PageHeader,
  SelectField,
  Spinner,
  TextField,
} from "../components/ui";
import { describeError } from "../lib/api";
import { t } from "../lib/i18n";
import { useAuth } from "../lib/auth";
import { formatDate } from "../lib/format";
import { describeAppliedRate } from "../lib/fx";
import {
  DEFAULT_CURRENCY,
  formatMinor,
  isValidCurrencyCode,
  normalizeCurrency,
} from "../lib/money";
import { useForecast } from "../lib/queries";
import { forecastChartRows, monthLabel } from "../lib/reports";
import type { ForecastMonth } from "../lib/types";

const ForecastChart = lazy(() =>
  import("../components/ForecastChart").then((module) => ({
    default: module.ForecastChart,
  })),
);

const HORIZONS = [3, 6, 12] as const;

function monthRows(months: readonly ForecastMonth[], currency: string) {
  return (
    <div className="overflow-x-auto">
      <table className="min-w-full divide-y divide-slate-200 text-sm">
        <caption className="sr-only">
          Projected income, expenses and net cashflow per month in {currency}
        </caption>
        <thead>
          <tr className="text-left text-xs font-medium uppercase tracking-wide text-slate-500">
            <th scope="col" className="py-2 pr-4">
              Month
            </th>
            <th scope="col" className="py-2 pr-4 text-right">
              Income
            </th>
            <th scope="col" className="py-2 pr-4 text-right">
              Expenses
            </th>
            <th scope="col" className="py-2 pr-4 text-right">
              Net
            </th>
            <th scope="col" className="py-2 text-right">
              Observed range
            </th>
          </tr>
        </thead>
        <tbody className="divide-y divide-slate-100">
          {months.map((month) => (
            <tr key={month.month}>
              <td className="py-2 pr-4 text-slate-700">{monthLabel(month.month)}</td>
              <td className="py-2 pr-4 text-right tabular-nums text-[#0a6b3d]">
                {formatMinor(month.expected_income_minor, currency)}
              </td>
              <td className="py-2 pr-4 text-right tabular-nums text-red-700">
                {formatMinor(month.expected_expenses_minor, currency)}
              </td>
              <td
                className={`py-2 pr-4 text-right font-medium tabular-nums ${
                  month.expected_net_minor < 0 ? "text-[#c7261b]" : "text-[#0a6b3d]"
                }`}
              >
                {formatMinor(month.expected_net_minor, currency)}
              </td>
              <td className="py-2 text-right tabular-nums text-slate-600">
                {formatMinor(month.lower_minor, currency)} –{" "}
                {formatMinor(month.upper_minor, currency)}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function ForecastPage() {
  const { user } = useAuth();
  const baseCurrency = user?.base_currency ?? DEFAULT_CURRENCY;
  const [months, setMonths] = useState<number>(6);
  const [currency, setCurrency] = useState(baseCurrency);
  const normalizedCurrency = normalizeCurrency(currency);
  const currencyInvalid =
    normalizedCurrency.length > 0 && !isValidCurrencyCode(normalizedCurrency);
  const activeCurrency = currencyInvalid
    ? baseCurrency
    : normalizedCurrency || baseCurrency;
  const forecastQuery = useForecast(months, activeCurrency, !currencyInvalid);
  const forecast = forecastQuery.data;
  const errorInfo = forecastQuery.error ? describeError(forecastQuery.error) : null;

  const insufficient = forecast?.method === "insufficient_history";
  const renewals = forecast?.months.flatMap((month) =>
    month.renewals.map((renewal) => ({ month: month.month, renewal })),
  );
  const hasRenewals = (renewals?.length ?? 0) > 0;

  return (
    <>
      <PageHeader
        title="Forecast"
        description="A cashflow projection from your real history, with a lower and upper observed range."
        actions={
          <div className="flex flex-wrap items-end gap-3">
            <div className="w-44">
              <SelectField
                label="Horizon"
                value={String(months)}
                onChange={(event) => setMonths(Number(event.target.value))}
              >
                {HORIZONS.map((horizon) => (
                  <option key={horizon} value={horizon}>
                    {horizon} months
                  </option>
                ))}
              </SelectField>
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

      {forecastQuery.isPending && !currencyInvalid ? (
        <Spinner label="Loading forecast" />
      ) : null}

      {forecast ? (
        <div className="space-y-4">
          <div className="border-2 border-[#111] bg-white px-3 py-2 text-sm text-[#5f5f5f]">
            <p>
              Method: {forecast.method.replace(/_/g, " ")} · Based on{" "}
              {forecast.based_on_months} month
              {forecast.based_on_months === 1 ? "" : "s"} of history · Currency{" "}
              {forecast.currency}.
            </p>
            <p className="mt-1 text-xs text-slate-500">
              Projection only. Subscription renewals are listed for information and are not
              added to the expected totals.
            </p>
            <div className="mt-2 space-y-1 text-xs text-slate-500">
              <p>{t(`Converted transactions: ${forecast.converted_transactions}`)}</p>
              <p>{t(`Excluded transactions: ${forecast.excluded_transactions}`)}</p>
            </div>
            {forecast.applied_rates.length > 0 ? (
              <div className="mt-2 border-t-2 border-[#111] pt-2">
                <p className="text-xs font-medium uppercase tracking-wide text-slate-500">
                  Applied FX rates
                </p>
                <ul className="mt-1 space-y-1 text-xs text-slate-700">
                  {forecast.applied_rates.map((rate, index) => (
                    <li
                      key={`${rate.from_currency}-${rate.to_currency}-${rate.rate_date}-${rate.reciprocal}-${index}`}
                    >
                      {describeAppliedRate(rate)}
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
          </div>

          {insufficient ? (
            <Card>
              <EmptyState
                title="Not enough history to forecast"
                description="The forecast needs at least one complete month with transactions. Nothing is invented; the table below shows the zero placeholders returned by the API."
              />
            </Card>
          ) : (
            <Card
              title="Expected net cashflow"
              description="The line is the expected net; the shaded area is the observed lower/upper range."
            >
              <Suspense fallback={<Spinner label="Loading chart" />}>
                <ForecastChart
                  rows={forecastChartRows(forecast.months)}
                  currency={forecast.currency}
                />
              </Suspense>
            </Card>
          )}

          <Card
            title="Projected months"
            description={`Month by month in ${forecast.currency}, straight from the forecast response.`}
          >
            {monthRows(forecast.months, forecast.currency)}
          </Card>

          <Card
            title="Subscription renewals"
            description="Known renewals stepped by cadence. Informational only."
          >
            {!hasRenewals ? (
              <EmptyState
                title="No known renewals"
                description="No detected or confirmed subscription renews inside this horizon."
              />
            ) : (
              <ul className="space-y-4">
                {forecast.months
                  .filter((month) => month.renewals.length > 0)
                  .map((month) => (
                    <li key={month.month}>
                      <h3 className="text-sm font-semibold text-slate-900">
                        {monthLabel(month.month)}
                      </h3>
                      <ul className="mt-1 divide-y divide-slate-100">
                        {month.renewals.map((renewal) => (
                          <li
                            key={`${month.month}-${renewal.subscription_id}`}
                            className="flex flex-wrap items-center justify-between gap-2 py-2 text-sm"
                          >
                            <span className="text-slate-800">{renewal.merchant}</span>
                            <span className="text-slate-600">
                              {formatMinor(renewal.amount_minor, forecast.currency)} ·{" "}
                              {formatDate(renewal.expected_date)}
                            </span>
                          </li>
                        ))}
                      </ul>
                    </li>
                  ))}
              </ul>
            )}
          </Card>
        </div>
      ) : null}
    </>
  );
}
