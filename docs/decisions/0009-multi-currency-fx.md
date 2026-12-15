# ADR 0009 — multi-currency FX with manual per-user rates

**Date:** 2026-12-14
**Status:** accepted

## Context

ADR 0003 kept reports, budgets and the forecast single-currency in v1: totals were exact for
the selected currency and foreign transactions were excluded and counted. Accounts and
transactions already store an ISO-4217 currency per row, and the product promises to work
across EUR, USD and VES, so users need a way to see totals in one currency.

A live rate feed brings external availability, licensing and historical-rate questions. The
first need is deterministic conversion with explicit rates the user owns and can audit,
shared consistently by the API and the offline clients.

## Decision

- **Manual per-user rates.** A user stores rates in the `fx_rates` table (migration
  `c4f1a9d2b7e6`) with `from_currency`, `to_currency`, `rate_date` and `rate_micros`.
  The currencies must differ and `rate_micros` must be positive; the rate means
  `1 from_currency = rate_micros / 1_000_000 to_currency`. Rates are exposed through
  `/v1/fx-rates` CRUD,
  the shared mutation service, sync push/pull/bootstrap, `/v1/export` and local backups.
- **Integer micros only.** Rates and conversions use integer arithmetic, never floats.
  Direct conversion is `amount_minor * rate_micros / 1_000_000`; reciprocal conversion is
  `amount_minor * 1_000_000 / rate_micros`; both round half away from zero with integer
  division. Rates reject zero and negative values and are capped at the int64 bound;
  the CLI parses decimal input with at most six decimal places into micros.
- **As-of resolution.** For a foreign transaction dated D and target currency C, the
  resolver picks the latest rate whose `rate_date <= D` for the direct pair, else the
  latest rate for the reverse pair used reciprocally. A rate dated after D never applies.
- **Missing rates exclude, preserving v1.** A foreign row with no resolvable rate is not
  guessed: it is counted in `excluded_transactions` and omitted from totals, matching the
  v1 contract. Reports, budgets and the forecast add
  `converted_transactions`, `excluded_transactions` and `applied_rates` to their
  responses; when no conversion happens the new fields stay at zero/empty and the note
  keeps the legacy single-currency wording. Existing clients that ignore the additive
  fields keep working.
- **Clients mirror the rules.** Android (Room schema v3) and desktop (SQLite schema v4)
  mirror `fx_rates` with the same outbox and sync path; the web client and the offline
  local ledger convert in TypeScript with BigInt integer parity. The CLI adds
  `fin fx list|add|remove`; the web Settings page manages rates and Reports/Forecast
  offer currency selectors and show the conversion metadata. Local profiles in Android
  and desktop compute report and budget conversion with the same as-of rule; forecast
  remains server-only in local mode. Backups include optional `fx_rates`.

## Consequences

- Cross-currency totals are reproducible and auditable: every converted report names the
  rates and dates it applied, and a missing rate stays visible instead of being silently
  estimated.
- Rate entry is manual. There is no automatic rate provider, historical import or
  cross-pair triangulation beyond direct/reciprocal lookup; adding new rates changes
  results only where the new rate is the latest effective rate on or before a row's date.
- Stored rates are user data: they sync, export and restore like the other financial
  entities and need the same local backup discipline.
- Database encryption at rest is implemented for the local Android and desktop ledgers in
  [ADR 0010](0010-database-encryption-at-rest.md); FX rates do not change that boundary.
  Server PostgreSQL volumes/dumps remain unencrypted at rest.
- ADR 0003's single-currency rule is superseded for conversion behavior while its v1
  default and exclusion semantics remain the compatibility baseline.

Related: [ADR 0003](0003-single-currency-reports.md), [ADR 0002](0002-mutation-service.md),
[ADR 0007](0007-local-first-clients.md), issue #45,
[`docs/local-first.md`](../local-first.md).
