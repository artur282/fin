# fin-desktop-local-parity

Objective: fix the desktop local-profile QA findings from v0.8.0 so the local mirror and offline layer match the current API schema and local-mode UX/localization is honest. Branch: `main`. Issue: #96. Delivery: ask-on-risk. Test runner: `make check` (py-core, API, CLI, web) and desktop `cargo test` (or `mbx test`).

## Specs

S1. Mirror schema v6 (`apps/fin-desktop/src-tauri/src/local/schema.rs`). Currency columns (accounts, transactions, subscriptions, budgets, goals, fx_rates from/to, profile base_currency) accept 3-10 uppercase alphanumeric codes matching the API `^[A-Z0-9]{3,10}$`. `categories` adds `bucket TEXT CHECK (bucket IS NULL OR bucket IN ('needs','wants','savings'))`. `transactions` adds `transfer_id TEXT` with index. `budgets.period` CHECK includes `'week'`. `goals` adds `priority INTEGER NOT NULL DEFAULT 100 CHECK (priority >= 0)`. Migration version 6 rebuilds the affected tables preserving every row, outbox mutation and conflict; `SCHEMA_VERSION` is 6 and a v5->v6 upgrade test covers preserved data.

S2. Local writes and projections (`write`/`apply` in Rust, `offline.ts` in web). Transaction/category/goal upserts and JSON projections include `transfer_id`, `bucket` and `priority`. Offline writer accepts `bucket` for categories, `priority` for goals, wide currencies, weekly budgets, and transaction PATCH/DELETE through the existing collection routes. Tauri rejection strings are wrapped so the real message reaches the UI instead of the generic connection error. Backup export/validation (`backup.rs`) carries and validates `bucket`, `priority`, `transfer_id`, `week` and 3-10 char currency codes (`is_currency`).

S3. Goal metrics in local reads. `/v1/goals` computes `progress_minor` from the linked account balance (opening + live transactions), plus `required_monthly_minor`, `months_left`, `buffer_minor` and `priority` with the same rules as the API `goal_metrics`.

S4. Onboarding currency and seed account. When the local base currency changes and the seeded account is untouched (sole active account, name `Cash`, type `cash`, opening balance 0, no transactions), the store updates the account currency to the new base currency in the same write path so choosing USD in onboarding leaves `Cash` in USD.

S5. Local-mode UX for server-only features. Plan page in a local profile shows a localized "not available in a device-only profile" notice instead of the raw offline-reader error and stuck loading. The transfer form on Transactions is replaced with a localized local-unavailable notice in local mode (server mode unchanged). Forecast and subscription-detection local messages are localized.

S6. Spanish localization gaps. Dictionary entries/patterns cover the reported English strings in a Spanish UI (Settings FX/backup/security copy, Ask counters/context, dashboard caption, reports/budgets/goals/categories/transactions/accounts copy and toasts, validation messages, offline messages, onboarding copy). `formatDate`/`formatDateTime` render in the active language, and category names in ledger tables are translated for display.

S7. Docs and tests. Update `docs/local-first.md` (local limits: transfers and planning stay server-only). Rust tests cover migration v6, wide currency writes, weekly budget, category bucket, goal priority, seed-account currency sync and backup roundtrip. Web tests cover offline writer fields, goal metrics, error surfacing, Plan and transfer local notices, date/category localization and i18n entries. `make check` and desktop cargo tests are green. Commits on `main` linked to #96.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S2 (Rust) | inline | done | `schema.rs` v6 migration (profile/accounts/transactions/subscriptions/budgets/goals/fx_rates rebuild + categories.bucket ALTER), `SCHEMA_VERSION = 6`, foreign-keys-off rebuild in `mod.rs`, apply/write/backup field support; `mbx test --offline --lib` 154 passed, `--bin fin-desktop` 77 passed / 2 ignored |
| T2 | S2, S3, S4 (web + Rust) | inline | done | `offline.ts` CREATE/PATCH fields (bucket, priority, week), transaction PATCH/DELETE, projections (transfer_id/bucket/priority), goal metrics (progress/required/monthly/buffer), native error wrapping in `api.ts`; `local_set_base_currency` syncs untouched seeded Cash account; `offline.test.ts` 38 passed |
| T3 | S5, S6 | inline | done | Plan local notice, transfer local notice, anomalies/suggestions/milestones local notices, `TransactionTable`/Reports/Budgets category `t()`, locale-aware `formatDate`/`formatDateTime`; i18n dictionary + patterns and mixed-node DOM translation |
| T4 | S7 | inline | done | docs/local-first.md, README, ROADMAP; web typecheck/build, vitest 50 files / 397 tests green; desktop lib 154 + bin 77 green |

## Log

L1 (user, verbatim): "si corrige todo eso, tambien mejora la parte donde se envian mensaje y se adjuntan  archivos y imagenes en Preguntar @pasted-image-1.png que esa tipo los chats de ia"

L2 (user, verbatim): "recuerda usar el modo ia aqui tienes una api key oc_sk_c97143e3153a_la-x5VDm2psiCefBNwE4nyOq-JQg3IKc (usa deepseek 4.1 flash)"

L3: Issue #96 opened for the QA fixes; QA findings live in issue #96 and memory topic qa/desktop-local-real-usage-2026-12-28.

L4: T1-T3 landed: mirror schema v6 (3-10 char currency codes, bucket, transfer_id, week budgets, goal priority), offline writer parity + goal metrics + native error surfacing, seeded Cash follows base currency, localized device-only notices for Plan/transfers/anomalies/suggestions/milestones, i18n gaps and locale-aware dates/table categories. Local verification: desktop lib 154 passed, bin 77 passed / 2 ignored; web typecheck/build ok, 50 files / 397 tests green.

L5: T4 landed: docs/local-first.md, README.md and ROADMAP.md updated; issues #96 and #97 closed after commits.

L6 (release + smoke evidence): v0.8.1 tag on 9f32e6d; Release run 52402571618 green with fin-android.apk, Fin_0.8.1_amd64.AppImage, Fin_0.8.1_x64-setup.exe, py_core-0.8.1 wheel+sdist, SHA256SUMS + .sig. Installed Windows app auto-updated 0.8.0 -> 0.8.1 (signature/checksum verified, installer relaunched); live smoke via CDP confirmed USDC account (`Fondo USDC`), category with bucket (Ocio/Deseos), weekly budget (Supermercado, Semanal · USD), goal creation from UI with computed progress ($1,558.00 de $2,400.00), transaction edit persisted (Gym Caracas), localized device-only notices for Plan/transfers/milestones and Spanish FX copy. The smoke found remaining composed-string ES gaps fixed under issue #99 (multi-text-node translation + t() templates for budget/FX/goal/Ask/update banner lines) and released as v0.8.2. Also fixed CI audit red with zbus 5.19.1 (#98).
