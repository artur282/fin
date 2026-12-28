import { useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import { api, describeError } from "../lib/api";
import { todayIsoDate } from "../lib/format";
import { formatRateMicros, parseRateToMicros } from "../lib/fx";
import { isValidCurrencyCode, normalizeCurrency } from "../lib/money";
import {
  ONLINE_FX_SOURCE,
  fetchOnlineFxRates,
  onlineRateInput,
  type OnlineFxQuote,
} from "../lib/onlineFx";
import { queryKeys, useFxRates } from "../lib/queries";
import type { Account, FxRate, FxRateCreateInput } from "../lib/types";
import { t } from "../lib/i18n";
import { Button, Card, EmptyState, ErrorBanner, Spinner, TextField } from "./ui";

const INVALIDATION_KEYS = [
  queryKeys.fxRates,
  queryKeys.reports,
  queryKeys.forecast,
  queryKeys.budgets,
] as const;

/** Currencies worth updating online: base, accounts and existing rates. */
function onlineTargetCurrencies(
  base: string,
  accounts: readonly Account[],
  rates: readonly FxRate[],
): string[] {
  const codes = new Set<string>();
  for (const account of accounts) {
    const code = normalizeCurrency(account.currency);
    if (isValidCurrencyCode(code)) {
      codes.add(code);
    }
  }
  for (const rate of rates) {
    for (const raw of [rate.from_currency, rate.to_currency]) {
      const code = normalizeCurrency(raw);
      if (isValidCurrencyCode(code)) {
        codes.add(code);
      }
    }
  }
  codes.delete(base);
  return [...codes].sort();
}

/**
 * FX rate management shared by server settings and the local profile.
 *
 * The same card talks to the API in a server profile and to the local mirror
 * (through the offline request layer) in a local profile, so a rate added here
 * applies to both reports and budgets in either mode.
 */
export function FxRatesCard({ baseCurrency }: { baseCurrency?: string }) {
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
  const [fetchingOnline, setFetchingOnline] = useState(false);
  const [updatingOnline, setUpdatingOnline] = useState(false);

  function invalidate() {
    for (const queryKey of INVALIDATION_KEYS) {
      void queryClient.invalidateQueries({ queryKey });
    }
  }

  async function fetchOnlineRate() {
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
    setFetchingOnline(true);
    try {
      const quote = await fetchOnlineFxRates(from);
      const rate = onlineRateInput(quote, to);
      setForm((previous) => ({
        ...previous,
        from_currency: from,
        to_currency: to,
        rate,
        rate_date: quote.rateDate,
        source: ONLINE_FX_SOURCE,
      }));
      setNotice(`Online rate ${from} → ${to} loaded for ${quote.rateDate}.`);
    } catch (caught) {
      setFormError(describeError(caught).message);
    } finally {
      setFetchingOnline(false);
    }
  }

  async function updateOnlineRates() {
    setFormError(null);
    setNotice(null);
    const base = normalizeCurrency(baseCurrency ?? "");
    if (!isValidCurrencyCode(base)) {
      setFormError("Set a default currency before updating online rates.");
      return;
    }
    setUpdatingOnline(true);
    try {
      let accounts: Account[] = [];
      try {
        accounts = await api.accounts();
      } catch {
        // Account currencies only widen the update; existing rates still apply.
      }
      const rates = ratesQuery.data ?? [];
      const targets = onlineTargetCurrencies(base, accounts, rates);
      if (targets.length === 0) {
        setNotice(`No other currencies to update from ${base}.`);
        return;
      }
      const quote: OnlineFxQuote = await fetchOnlineFxRates(base);
      let created = 0;
      let updated = 0;
      let skipped = 0;
      for (const target of targets) {
        const micros = quote.ratesMicros[target];
        if (micros === undefined) {
          skipped += 1;
          continue;
        }
        const existing = rates.find(
          (rate) =>
            normalizeCurrency(rate.from_currency) === base &&
            normalizeCurrency(rate.to_currency) === target &&
            rate.rate_date === quote.rateDate,
        );
        if (existing) {
          if (
            existing.rate_micros === micros &&
            (existing.source ?? "manual") === ONLINE_FX_SOURCE
          ) {
            skipped += 1;
            continue;
          }
          await api.updateFxRate(existing.id, {
            rate_micros: micros,
            source: ONLINE_FX_SOURCE,
          });
          updated += 1;
          continue;
        }
        await api.createFxRate({
          from_currency: base,
          to_currency: target,
          rate_date: quote.rateDate,
          rate_micros: micros,
          source: ONLINE_FX_SOURCE,
        });
        created += 1;
      }
      invalidate();
      setNotice(
        `Online rates for ${base} (${quote.rateDate}): ${created} created, ${updated} updated, ${skipped} skipped.`,
      );
    } catch (caught) {
      setFormError(describeError(caught).message);
    } finally {
      setUpdatingOnline(false);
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
                    {t(
                      `Effective ${rate.rate_date} · source ${rate.source ?? "manual"} · ${rate.rate_micros} micros per 1 ${rate.from_currency}`,
                    )}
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
          <div className="flex flex-wrap gap-2">
            <Button type="submit" disabled={createMutation.isPending}>
              {createMutation.isPending ? "Adding…" : "Add FX rate"}
            </Button>
            <Button
              type="button"
              variant="secondary"
              onClick={() => void fetchOnlineRate()}
              disabled={fetchingOnline}
            >
              {fetchingOnline ? "Fetching…" : "Fetch online rate"}
            </Button>
          </div>
        </form>

        <div className="space-y-3 border-t-2 border-[#111] pt-4">
          <div>
            <h3 className="text-sm font-semibold text-[#111]">Online rates</h3>
            <p className="mt-1 text-xs leading-relaxed text-slate-500">
              Fetch the latest rates from open.er-api.com for the default currency against
              every currency in your accounts and FX rates. Requires internet access; nothing
              is sent except the base currency code.
            </p>
          </div>
          <Button
            type="button"
            variant="secondary"
            onClick={() => void updateOnlineRates()}
            disabled={updatingOnline}
          >
            {updatingOnline ? "Updating…" : "Update online rates"}
          </Button>
        </div>
      </div>
    </Card>
  );
}
