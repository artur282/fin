import { useEffect, useId, useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";

import { api, describeError } from "../lib/api";
import { formatDate, todayIsoDate } from "../lib/format";
import { formatRateMicros, groupRatesByPair, parseRateToMicros } from "../lib/fx";
import { isValidCurrencyCode, normalizeCurrency } from "../lib/money";
import {
  ONLINE_FX_SOURCE,
  fetchOnlineFxRates,
  onlineRateInput,
  type OnlineFxQuote,
} from "../lib/onlineFx";
import { queryKeys, useAccounts, useFxRates } from "../lib/queries";
import type { Account, FxRate, FxRateCreateInput } from "../lib/types";
import { t } from "../lib/i18n";
import { Button, Card, EmptyState, ErrorBanner, Spinner, TextField } from "./ui";

const INVALIDATION_KEYS = [
  queryKeys.fxRates,
  queryKeys.reports,
  queryKeys.forecast,
  queryKeys.budgets,
] as const;

/** Common codes offered as suggestions in the manual form. */
const COMMON_CURRENCIES = [
  "USD",
  "EUR",
  "VES",
  "ARS",
  "GBP",
  "BRL",
  "COP",
  "MXN",
  "CLP",
  "PEN",
  "UYU",
];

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
 * The card is anchored to the default currency: it names the other currencies
 * in use, offers one explicit online update for them, and keeps a manual form
 * whose left side defaults to the default currency. The same card talks to the
 * API in a server profile and to the local mirror (through the offline request
 * layer) in a local profile, so a rate added here applies to reports, budgets
 * and transfers in either mode.
 */
export function FxRatesCard({ baseCurrency }: { baseCurrency?: string }) {
  const queryClient = useQueryClient();
  const ratesQuery = useFxRates();
  const accountsQuery = useAccounts();
  const currencyListId = useId();
  const base = normalizeCurrency(baseCurrency ?? "");
  const hasBase = isValidCurrencyCode(base);

  const [form, setForm] = useState({
    from_currency: base,
    to_currency: "",
    rate: "",
    rate_date: todayIsoDate(),
    source: "manual",
  });
  const [formError, setFormError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [fetchingOnline, setFetchingOnline] = useState(false);
  const [updatingOnline, setUpdatingOnline] = useState(false);

  useEffect(() => {
    setForm((previous) =>
      previous.from_currency === base ? previous : { ...previous, from_currency: base },
    );
  }, [base]);

  function invalidate() {
    for (const queryKey of INVALIDATION_KEYS) {
      void queryClient.invalidateQueries({ queryKey });
    }
  }

  function validatedPair(): { from: string; to: string } | null {
    const from = normalizeCurrency(form.from_currency);
    const to = normalizeCurrency(form.to_currency);
    if (!isValidCurrencyCode(from)) {
      setFormError("From currency must be a 3-10 character uppercase code.");
      return null;
    }
    if (!isValidCurrencyCode(to)) {
      setFormError("To currency must be a 3-10 character uppercase code.");
      return null;
    }
    if (from === to) {
      setFormError("From and to currencies must differ.");
      return null;
    }
    return { from, to };
  }

  async function fetchOnlineRate() {
    setFormError(null);
    setNotice(null);
    const pair = validatedPair();
    if (pair === null) {
      return;
    }
    setFetchingOnline(true);
    try {
      const quote = await fetchOnlineFxRates(pair.from);
      const rate = onlineRateInput(quote, pair.to);
      setForm((previous) => ({
        ...previous,
        from_currency: pair.from,
        to_currency: pair.to,
        rate,
        rate_date: quote.rateDate,
        source: ONLINE_FX_SOURCE,
      }));
      setNotice(`Online rate ${pair.from} → ${pair.to} loaded for ${quote.rateDate}.`);
    } catch (caught) {
      setFormError(describeError(caught).message);
    } finally {
      setFetchingOnline(false);
    }
  }

  async function updateOnlineRates() {
    setFormError(null);
    setNotice(null);
    if (!hasBase) {
      setFormError("Set a default currency first to use FX rates.");
      return;
    }
    setUpdatingOnline(true);
    try {
      let accounts = accountsQuery.data;
      if (!accounts) {
        try {
          accounts = await api.accounts();
        } catch {
          // Account currencies only widen the update; existing rates still apply.
          accounts = [];
        }
      }
      const rates = ratesQuery.data ?? [];
      const targets = onlineTargetCurrencies(base, accounts, rates);
      if (targets.length === 0) {
        setNotice("No other currencies in use.");
        return;
      }
      const quote: OnlineFxQuote = await fetchOnlineFxRates(base);
      const saved: string[] = [];
      const unavailable: string[] = [];
      for (const target of targets) {
        const micros = quote.ratesMicros[target];
        if (micros === undefined) {
          unavailable.push(target);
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
            continue;
          }
          await api.updateFxRate(existing.id, {
            rate_micros: micros,
            source: ONLINE_FX_SOURCE,
          });
          saved.push(target);
          continue;
        }
        await api.createFxRate({
          from_currency: base,
          to_currency: target,
          rate_date: quote.rateDate,
          rate_micros: micros,
          source: ONLINE_FX_SOURCE,
        });
        saved.push(target);
      }
      invalidate();
      if (saved.length === 0 && unavailable.length === 0) {
        setNotice("Online rates are already up to date.");
      } else if (saved.length === 0) {
        setNotice(`No online rate for ${unavailable.join(", ")}.`);
      } else {
        const missing =
          unavailable.length > 0
            ? ` No online rate for ${unavailable.join(", ")}.`
            : "";
        setNotice(
          `Updated online rates for ${base} (${quote.rateDate}): ${saved.join(", ")}.${missing}`,
        );
      }
    } catch (caught) {
      setFormError(describeError(caught).message);
    } finally {
      setUpdatingOnline(false);
    }
  }

  const createMutation = useMutation({
    mutationFn: (input: FxRateCreateInput) => api.createFxRate(input),
    onSuccess: () => {
      setForm((previous) => ({
        ...previous,
        to_currency: "",
        rate: "",
        rate_date: todayIsoDate(),
        source: "manual",
      }));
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

    const pair = validatedPair();
    if (pair === null) {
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
      from_currency: pair.from,
      to_currency: pair.to,
      rate_date: form.rate_date,
      rate_micros: rateMicros,
      source,
    });
  }

  function handleDelete(rate: FxRate) {
    const from = normalizeCurrency(rate.from_currency);
    const to = normalizeCurrency(rate.to_currency);
    const label = `1 ${from} = ${formatRateMicros(rate.rate_micros)} ${to}`;
    const confirmed = window.confirm(
      t(`Delete the rate ${label} for ${formatDate(rate.rate_date)}?`),
    );
    if (!confirmed) {
      return;
    }
    setNotice(null);
    setFormError(null);
    deleteMutation.mutate(rate.id);
  }

  const rates = ratesQuery.data ?? [];
  const accounts = accountsQuery.data ?? [];
  const queryError = ratesQuery.error ? describeError(ratesQuery.error) : null;
  const targets = hasBase ? onlineTargetCurrencies(base, accounts, rates) : [];
  const groups = groupRatesByPair(rates);

  const suggestions = new Set<string>(COMMON_CURRENCIES);
  if (hasBase) {
    suggestions.add(base);
  }
  for (const account of accounts) {
    const code = normalizeCurrency(account.currency);
    if (isValidCurrencyCode(code)) {
      suggestions.add(code);
    }
  }
  for (const rate of rates) {
    for (const raw of [rate.from_currency, rate.to_currency]) {
      const code = normalizeCurrency(raw);
      if (isValidCurrencyCode(code)) {
        suggestions.add(code);
      }
    }
  }

  const fromCode = normalizeCurrency(form.from_currency);
  const toCode = normalizeCurrency(form.to_currency);
  const pairValid =
    isValidCurrencyCode(fromCode) && isValidCurrencyCode(toCode) && fromCode !== toCode;
  const rateHint = pairValid
    ? `1 ${fromCode} = ? ${toCode}`
    : "Up to 6 decimal places.";
  let preview: string | null = null;
  if (pairValid) {
    try {
      preview = `1 ${fromCode} = ${formatRateMicros(parseRateToMicros(form.rate))} ${toCode}`;
    } catch {
      preview = null;
    }
  }

  return (
    <Card
      title="FX rates"
      description={
        hasBase
          ? `Reports and budgets convert transactions in other currencies to ${base} using these rates.`
          : "Reports and budgets convert transactions in other currencies using these rates."
      }
    >
      <div className="space-y-4">
        {queryError ? (
          <ErrorBanner message={queryError.message} requestId={queryError.requestId} />
        ) : null}

        {hasBase ? (
          <div className="border-2 border-[#111] p-3">
            <p className="text-sm font-medium text-[#111]">
              {`Default currency: ${base}`}
            </p>
            <p className="mt-1 text-xs text-[#5f5f5f]">
              {targets.length > 0
                ? `Other currencies in use: ${targets.join(", ")}`
                : "No other currencies in use."}
            </p>
            {targets.length > 0 ? (
              <div className="mt-3 flex flex-wrap items-center gap-3">
                <Button
                  type="button"
                  onClick={() => void updateOnlineRates()}
                  disabled={updatingOnline}
                >
                  {updatingOnline ? "Updating…" : "Update online rates"}
                </Button>
                <p className="text-xs text-[#5f5f5f]">
                  Fetches the latest rates from open.er-api.com for these currencies. Only
                  the currency code is sent.
                </p>
              </div>
            ) : null}
          </div>
        ) : (
          <p className="text-sm text-[#5f5f5f]">
            Set a default currency first to use FX rates.
          </p>
        )}

        {notice ? (
          <p
            role="status"
            className="border-2 border-[#0a6b3d] bg-[#e2f0e7] px-3 py-2 text-[10px] font-bold uppercase tracking-[0.06em] text-[#0a6b3d]"
          >
            {notice}
          </p>
        ) : null}
        <ErrorBanner message={formError} />

        {ratesQuery.isPending ? (
          <Spinner label="Loading FX rates" />
        ) : rates.length === 0 ? (
          <EmptyState
            title="No FX rates yet"
            description="Update online rates or add one manually below."
          />
        ) : (
          <ul className="divide-y divide-slate-100">
            {groups.map((group) => (
              <li key={`${group.from_currency}/${group.to_currency}`} className="py-3">
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-slate-900">
                      {`1 ${group.from_currency} = ${formatRateMicros(group.latest.rate_micros)} ${group.to_currency}`}
                    </p>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {`${formatDate(group.latest.rate_date)} · ${group.latest.source ?? "manual"}`}
                    </p>
                  </div>
                  <Button
                    variant="danger"
                    aria-label={`Delete FX rate ${group.from_currency}/${group.to_currency} ${group.latest.rate_date}`}
                    onClick={() => handleDelete(group.latest)}
                    disabled={deleteMutation.isPending}
                  >
                    Delete
                  </Button>
                </div>
                {group.older.length > 0 ? (
                  <details className="mt-2">
                    <summary className="cursor-pointer text-xs font-medium text-[#5f5f5f]">
                      {group.older.length === 1
                        ? "1 earlier rate"
                        : `${group.older.length} earlier rates`}
                    </summary>
                    <ul className="mt-2 space-y-2 border-l-2 border-[#d4d4d4] pl-3">
                      {group.older.map((rate) => (
                        <li
                          key={rate.id}
                          className="flex flex-wrap items-center justify-between gap-2"
                        >
                          <div>
                            <p className="text-sm text-slate-900">
                              {`1 ${group.from_currency} = ${formatRateMicros(rate.rate_micros)} ${group.to_currency}`}
                            </p>
                            <p className="text-xs text-slate-500">
                              {`${formatDate(rate.rate_date)} · ${rate.source ?? "manual"}`}
                            </p>
                          </div>
                          <Button
                            variant="danger"
                            aria-label={`Delete FX rate ${group.from_currency}/${group.to_currency} ${rate.rate_date}`}
                            onClick={() => handleDelete(rate)}
                            disabled={deleteMutation.isPending}
                          >
                            Delete
                          </Button>
                        </li>
                      ))}
                    </ul>
                  </details>
                ) : null}
              </li>
            ))}
          </ul>
        )}

        {hasBase ? (
          <form onSubmit={handleSubmit} className="space-y-3 border-t-2 border-[#111] pt-4">
            <h3 className="text-sm font-semibold text-[#111]">Add a rate manually</h3>
            <div className="grid gap-3 sm:grid-cols-3">
              <TextField
                label="From currency"
                list={currencyListId}
                maxLength={10}
                autoComplete="off"
                spellCheck={false}
                value={form.from_currency}
                onChange={(event) =>
                  setForm({ ...form, from_currency: event.target.value.toUpperCase() })
                }
              />
              <TextField
                label="Rate"
                inputMode="decimal"
                autoComplete="off"
                hint={rateHint}
                value={form.rate}
                onChange={(event) => setForm({ ...form, rate: event.target.value })}
              />
              <TextField
                label="To currency"
                list={currencyListId}
                maxLength={10}
                autoComplete="off"
                spellCheck={false}
                placeholder="USD"
                value={form.to_currency}
                onChange={(event) =>
                  setForm({ ...form, to_currency: event.target.value.toUpperCase() })
                }
              />
            </div>
            <datalist id={currencyListId}>
              {[...suggestions].sort().map((code) => (
                <option key={code} value={code} />
              ))}
            </datalist>
            {preview ? (
              <p className="text-sm font-medium text-[#111]">{preview}</p>
            ) : null}
            <details>
              <summary className="cursor-pointer text-[11px] font-bold uppercase tracking-[0.12em] text-[#111]">
                Date and source
              </summary>
              <div className="mt-3 grid gap-3 sm:grid-cols-2">
                <TextField
                  label="Date"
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
            </details>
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
        ) : null}
      </div>
    </Card>
  );
}
