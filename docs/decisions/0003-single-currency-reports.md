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
