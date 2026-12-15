# 0003 — Reports and forecast are single-currency in v1

Status: accepted (2026-12-11)

## Context

Fin stores every account in its own ISO-4217 currency and every transaction in
its account currency. The plan (§3.6) eventually converts everything to the base
currency with explicit FX rates and the rate date. v1 has no rate source, no
historical rates and no policy for which date a rate belongs to.

## Decision

Monthly reports, budgets and the cashflow forecast operate on one currency at a
time. The default is the user's base currency and the caller may pass another
ISO-4217 code. Transactions in other currencies are not converted: they are
excluded and counted in `excluded_transactions`, and the report carries a note
that says so. Budget status is filtered to the same currency.

## Consequences

- Totals are exact for the selected currency and never silently mix currencies.
- Cross-currency net worth and a converted report wait for the FX milestone; the
  API shape already accepts a currency parameter, so adding conversion does not
  break clients.
- The web shows the note next to the totals so the exclusion is visible.

## Amendment (2026-12-14): superseded by ADR 0009

The single-currency rule above is superseded for conversion behavior by
[ADR 0009](0009-multi-currency-fx.md). Reports, budgets and the forecast now convert
foreign-currency rows with manual per-user FX rates resolved as of each transaction's date
(integer micros, direct then reciprocal, half away from zero), and return additive
`converted_transactions`, `excluded_transactions` and `applied_rates` metadata.

The v1 defaults remain the compatibility baseline: the default currency is still the
user's base currency, a missing rate excludes the row and counts it in
`excluded_transactions`, and when no conversion happens the legacy single-currency note
is still returned. The original decision text is kept unchanged for history.
