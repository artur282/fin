# Multi-currency FX conversion (issue #45)

Branch: main. Delivery: feature commits on main. Test runner: make check, cargo test, make android-check.

## Specs

- S1. Add an `fx_rates` table and `fx_rate` sync entity: id UUID, user_id FK cascade, from_currency/to_currency 3-letter codes (distinct), rate_date, rate_micros bigint > 0 (1 from = rate_micros / 1_000_000 to), version, timestamps, deleted_at; unique active (user_id, from_currency, to_currency, rate_date); Alembic revision on head a8e2901cb0b8; CRUD endpoints /v1/fx-rates through the mutation service; included in sync push/pull/bootstrap and /v1/export.
- S2. Integer-only conversion helper (no floats) using rate effective on the money date (latest rate_date <= date), direct pair then reciprocal of the reverse pair; deterministic rounding half away from zero; used by reports, budgets and forecast. Transactions with no resolvable rate keep the existing excluded_transactions/note behavior; rows converted are no longer excluded. Response surfaces conversion metadata (counts/rates or note).
- S3. Monthly report, budget status and forecast convert foreign-currency rows at each transaction date (renewals at expected_date/next_renewal) into the requested/report/budget currency.
- S4. Web and offline mirror: Settings FX rate CRUD card (server and local profile), Reports/Forecast currency selectors passed to API, local-ledger/offline mirror stores fx rates and applies the same integer conversion; desktop SQLite and Android Room sync entity additions are included for parity (migration, bootstrap/apply/push, outbox/conflicts whitelist, backup).
- S5. CLI: `fin fx` list/add/remove; `fin report --currency` and `fin forecast --currency` work with conversion.
- S6. Tests cover integer conversion, missing rate, reciprocal, CRUD/sync/export, web UI and local calculations; make check, cargo test and make android-check green; ADR and docs updated.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3, S5 | delegated | done | commit FX API+CLI: 214 API + 106 CLI tests green; alembic c4f1a9d2b7e6 |
| T2 | S4 web/offline | delegated | done | FX card, currency selectors, local-ledger BigInt parity, offline mirror; web 251 tests + build green |
| T3 | S4 desktop/Android mirrors | delegated | done | Android Room v3 + desktop SQLite v4 fx_rates sync/backup/conversion; android 210 tests, cargo 121+72/+1 ignored, clippy green |
| T4 | verification/docs | inline | done | README/ROADMAP/docs/ADR 0009 updated; full make check (80/307/116/295), android-check, cargo 126+72, clippy green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): reports filter Transaction.currency == currency in services/reports.py; budgets filter in services/budgets.py; web/local-ledger.ts and Android LocalLedgerRepository mirror rules; forecast is server-only; latest alembic a8e2901cb0b8. Existing single-currency behavior and tests must stay green.

L3 (API+CLI, 2026-12-14): fx_rates model/migration c4f1a9d2b7e6, fx_rate sync entity, /v1/fx-rates CRUD, bootstrap/export, integer services/fx.py (direct, reciprocal, as-of, half-away rounding), reports/budgets/forecast conversion with additive metadata and legacy note preserved when no conversion, fin fx CLI and forecast conversion line. TDD RED then GREEN; make api-check cli-check green 214 API + 106 CLI. Web/local client UI and desktop/Android mirrors remain T2/T3.

L4 (web+offline, 2026-12-14): FxRate/AppliedFxRate types, /v1/fx-rates API/queries, Settings FX card server+local, Reports/Forecast currency selectors with conversion metadata, BigInt local conversion parity, offline mirror fx_rate read/write; web typecheck, 251 tests, build green.
L5 (Android+desktop mirrors, 2026-12-14): Android Room v3 migration + fx_rate sync/backup/ledger conversion/Settings card/Reports currency selector (210 tests, android-check green); desktop schema v4 migration + fx_rate entity bootstrap/apply/push/write/backup optional arrays (cargo 121 lib + 72 bin +1 ignored, clippy green).

L6 (final verification, 2026-12-14): full gates green: make check (py-core 80, API 307, CLI 116, web 295), make android-check, desktop cargo 126 lib + 72 bin (+1 ignored) + clippy -D warnings; alembic single head f4a7c2e9b1d6.
