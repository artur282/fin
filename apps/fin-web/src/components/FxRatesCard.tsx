import { useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import { api, describeError } from "../lib/api";
import { todayIsoDate } from "../lib/format";
import { formatRateMicros, parseRateToMicros } from "../lib/fx";
import { isValidCurrencyCode, normalizeCurrency } from "../lib/money";
import { queryKeys, useFxRates } from "../lib/queries";
import type { FxRate, FxRateCreateInput } from "../lib/types";
import { Button, Card, EmptyState, ErrorBanner, Spinner, TextField } from "./ui";

const INVALIDATION_KEYS = [
  queryKeys.fxRates,
  queryKeys.reports,
  queryKeys.forecast,
  queryKeys.budgets,
] as const;

/**
 * FX rate management shared by server settings and the local profile.
 *
 * The same card talks to the API in a server profile and to the local mirror
 * (through the offline request layer) in a local profile, so a rate added here
 * applies to both reports and budgets in either mode.
 */
export function FxRatesCard() {
  const queryClient = useQueryClient();
  const ratesQuery = useFxRates();
  const [form, setForm] = useState({
    from_currency: "",
    to_currency: "",
    rate: "",
    rate_date: todayIsoDate(),
    source: "manual",
  });
  const [formError, setFormError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  function invalidate() {
    for (const queryKey of INVALIDATION_KEYS) {
      void queryClient.invalidateQueries({ queryKey });
    }
  }

  const createMutation = useMutation({
    mutationFn: (input: FxRateCreateInput) => api.createFxRate(input),
    onSuccess: () => {
      setForm((previous) => ({ ...previous, rate: "" }));
      setFormError(null);
      setNotice("FX rate added.");
      invalidate();
    },
    onError: (caught) => {
      setNotice(null);
      setFormError(describeError(caught).message);
    },
  });

  const deleteMutation = useMutation({
    mutationFn: (id: string) => api.deleteFxRate(id),
    onSuccess: () => {
      setFormError(null);
      setNotice("FX rate deleted.");
      invalidate();
    },
    onError: (caught) => {
      setNotice(null);
      setFormError(describeError(caught).message);
    },
  });

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setFormError(null);
    setNotice(null);

    const from = normalizeCurrency(form.from_currency);
    const to = normalizeCurrency(form.to_currency);
    if (!isValidCurrencyCode(from)) {
      setFormError("From currency must be a 3-10 character uppercase code.");
      return;
    }
    if (!isValidCurrencyCode(to)) {
      setFormError("To currency must be a 3-10 character uppercase code.");
      return;
    }
    if (from === to) {
      setFormError("From and to currencies must differ.");
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(form.rate_date)) {
      setFormError("Choose a rate date.");
      return;
    }
    let rateMicros: number;
    try {
      rateMicros = parseRateToMicros(form.rate);
    } catch (caught) {
      setFormError(caught instanceof Error ? caught.message : String(caught));
      return;
    }

    const source = form.source.trim() || "manual";
    if (source.length > 40) {
      setFormError("Source must be at most 40 characters.");
      return;
    }

    createMutation.mutate({
      from_currency: from,
      to_currency: to,
      rate_date: form.rate_date,
      rate_micros: rateMicros,
      source,
    });
  }

  function handleDelete(rate: FxRate) {
    const confirmed = window.confirm(
      `Delete the ${rate.from_currency} → ${rate.to_currency} rate for ${rate.rate_date}?`,
    );
    if (!confirmed) {
      return;
    }
    setNotice(null);
    setFormError(null);
    deleteMutation.mutate(rate.id);
  }

  const rates = ratesQuery.data ?? [];
  const queryError = ratesQuery.error ? describeError(ratesQuery.error) : null;

  return (
    <Card
      title="FX rates"
      description="1 from currency equals the entered rate in the to currency. Reports and budgets use the latest rate on or before each transaction date, direct or reciprocal."
    >
      <div className="space-y-4">
        {queryError ? (
          <ErrorBanner message={queryError.message} requestId={queryError.requestId} />
        ) : null}
        {ratesQuery.isPending ? (
          <Spinner label="Loading FX rates" />
        ) : rates.length === 0 ? (
          <EmptyState
            title="No FX rates yet"
            description="Add a rate to convert transactions in other currencies for reports and budgets."
          />
        ) : (
          <ul className="divide-y divide-slate-100">
            {rates.map((rate) => (
              <li
                key={rate.id}
                className="flex flex-wrap items-center justify-between gap-3 py-3"
              >
                <div className="min-w-0">
                  <p className="truncate text-sm font-medium text-slate-900">
                    {rate.from_currency} → {rate.to_currency} ·{" "}
                    {formatRateMicros(rate.rate_micros)}
                  </p>
                  <p className="mt-0.5 text-xs text-slate-500">
                    Effective {rate.rate_date} · source {rate.source ?? "manual"} ·{" "}
                    {rate.rate_micros} micros per 1 {rate.from_currency}
                  </p>
                </div>
                <Button
                  variant="danger"
                  aria-label={`Delete FX rate ${rate.from_currency}/${rate.to_currency} ${rate.rate_date}`}
                  onClick={() => handleDelete(rate)}
                  disabled={deleteMutation.isPending}
                >
                  Delete
                </Button>
              </li>
            ))}
          </ul>
        )}

        <form onSubmit={handleSubmit} className="space-y-3 border-t-2 border-[#111] pt-4">
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">
            <TextField
              label="From currency"
              maxLength={10}
              autoComplete="off"
              spellCheck={false}
              hint="3-10 character code."
              value={form.from_currency}
              onChange={(event) =>
                setForm({ ...form, from_currency: event.target.value.toUpperCase() })
              }
            />
            <TextField
              label="To currency"
              maxLength={10}
              autoComplete="off"
              spellCheck={false}
              hint="3-10 character code."
              value={form.to_currency}
              onChange={(event) =>
                setForm({ ...form, to_currency: event.target.value.toUpperCase() })
              }
            />
            <TextField
              label="Rate"
              inputMode="decimal"
              autoComplete="off"
              hint="Decimal, up to 6 places. 1 from = rate to."
              value={form.rate}
              onChange={(event) => setForm({ ...form, rate: event.target.value })}
            />
            <TextField
              label="Rate date"
              type="date"
              value={form.rate_date}
              onChange={(event) => setForm({ ...form, rate_date: event.target.value })}
            />
            <TextField
              label="Source"
              maxLength={40}
              autoComplete="off"
              hint="Optional label: manual, BCV, P2P..."
              placeholder="manual"
              value={form.source}
              onChange={(event) => setForm({ ...form, source: event.target.value })}
            />
          </div>
          <ErrorBanner message={formError} />
          {notice ? (
            <p
              role="status"
              className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
            >
              {notice}
            </p>
          ) : null}
          <Button type="submit" disabled={createMutation.isPending}>
            {createMutation.isPending ? "Adding…" : "Add FX rate"}
          </Button>
        </form>
      </div>
    </Card>
  );
}
