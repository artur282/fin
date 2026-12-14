# local-first-clients

Objective: make `apps/fin-android` and `apps/fin-desktop` usable without a Fin API, with an optional server for sync, while keeping the browser/web-server path unchanged. Issue: #28. Branch: `main`. Delivery: work-unit commits on `main`. Runners: `make check`, `make android-check`, `cargo test` in `apps/fin-desktop/src-tauri`, `npm run typecheck && npm run test` in `apps/fin-web`.

## Specs

S1. First run. With no server session and no local profile, Android shows a welcome with `Use on this device` and `Connect to a server`; desktop shows the equivalent welcome inside the bundled web build. `Use on this device` creates the local profile without any network request. `Connect to a server` opens the existing login/register flow. A plain browser keeps the existing login page.

S2. Local profile. A local profile is a device-only identity stored locally: a stable profile id, `base_currency` (default `EUR`) and mode `local`. It has no access or refresh token and never calls `/v1/auth/*`. Android stores it in the existing `TokenStore`; desktop stores it in the native SQLite profile row exposed by a new `local_profile` command.

S3. Local seed. On first local use, when the ledger is empty, create one account `Cash` (type `cash`, base currency, opening balance 0) and these categories: `Salary` (income), `Rent`, `Groceries`, `Transport`, `Utilities`, `Entertainment` (expense), `Transfer` (transfer). Seed rows are normal local creates queued in the outbox exactly once. A second init is a no-op.

S4. Local balances. The local equivalent of `GET /v1/accounts/balances`: every non-deleted account (archived excluded unless `include_archived=true`) with `account_id`, `name`, `currency`, `balance_minor = opening_balance_minor + sum(non-deleted transaction amounts for the account)`, ordered by `created_at, id`. Android Home keeps grouping balances by currency.

S5. Local monthly report. Mirror `apps/fin-api/src/fin_api/services/reports.py` exactly for one currency and month: income = sum of positive amounts; expenses = sum of `-negative`; net = income - expenses; top 5 expense categories by total (uncategorized -> `Uncategorized`); top 5 counterparties (null or empty -> `Unknown`); active subscription summary (status `detected` or `confirmed`; monthly normalization weekly `*52//12`, quarterly `//3`, yearly `//12`); budget variance from S6; `excluded_transactions` = count of non-deleted transactions in the month in other currencies; note = `Only <CUR> transactions are included; <n> transactions in other currencies are excluded because v1 has no FX conversion.` The month label matches `services/periods.py::month_label` (`YYYY-MM`, for example `2026-12`). Local reads must include every active row: no 500-row truncation in balances, reports or offline collections.

S6. Local budget status. Mirror `apps/fin-api/src/fin_api/services/budgets.py`: for each non-deleted budget in the requested period (or all), window from `period_bounds(period, month)`; spent = sum of `-amount_minor` for expense transactions in the budget currency and window, restricted to the budget category subtree when `category_id` is set; remaining = amount - spent; percent = `spent*100//amount`; alert `over` when spent > amount, `warning` when percent >= 80, else `ok`; include the category name.

S7. Local writes. Every local create, update or delete applies to Room/SQLite and enqueues one coalesced outbox mutation through the existing engines. Local mode never requires a bootstrapped mirror and never calls the API. Existing Android Moves and desktop native writes keep their behavior.

S8. Desktop routing. When the Tauri bridge is present and the profile is `local`, supported `/v1/...` requests are served from the native mirror by default (online or offline) and the bootstrap check is bypassed. The browser build and the desktop server profile keep the current HTTP behavior. Supported local surface: accounts, categories, transactions, subscriptions, budgets, goals, `/v1/accounts/balances`, `/v1/reports/monthly`, `/v1/budgets/status`. Forecast, imports, AI, export, devices, `/v1/me` and subscription detection stay server-only and return a typed message that names the feature and asks to connect a server; the UI shows that message instead of failing silently.

S9. Android local screens. Home and Reports read from Room and never call the API in local mode; Moves and account detail keep using Room. The label `<n> transfers excluded` becomes `<n> transactions in other currencies excluded` on Home and Reports, matching the API meaning of `excluded_transactions`.

S10. Connect server and upload (Android). From local Settings, `Connect to a server` asks for API URL, email and password. It logs in (or registers when the server has no user). Before changing local state it checks the server is empty. If empty, it pushes every outbox mutation in bounded batches, applies the results, then runs the normal bootstrap/pull; on success it stores the server tokens, leaves local mode and keeps the data. If the server has data it must not upload; it offers `Use server data` (explicit destructive confirmation, then clears local state and bootstraps) or `Cancel`. Any failure leaves the local profile and data intact.

S11. Connect server and upload (desktop). The bundled desktop build can connect to a server from local Settings with a URL, email and password. If the server is empty, it uploads the local outbox through the native sync engine and switches to server mode; if not, it offers `Use server data` or `Cancel`. Tokens are kept in memory for the session. A restart with a server profile and no restored session renders the on-device copy in a local fallback mode, with a notice and a reconnect action; the native profile stays server. A persistent desktop credential store is a follow-up.

S12. Quality. Every new behavior has a test; existing suites stay green: `make check`, `make android-check`, `cargo test` in `apps/fin-desktop`, and `npm run typecheck && npm run test` in `apps/fin-web`. No secret, token or personal data is logged or committed. Docs: README, ROADMAP, `docs/decisions/0007-local-first-clients.md` and `docs/local-first.md`. UI copy is English.

## Assumptions

- A1. One profile per install (the existing single-user default).
- A2. Local base currency defaults to `EUR` and is configurable in Settings; local reports never convert currencies, matching the v1 server rule.
- A3. Room and SQLite are not encrypted in this slice; at-rest encryption is a follow-up.
- A4. Android upload uses the existing sync protocol and requires an empty server account.
- A5. Desktop persistent server credentials are out of scope; the server session lives in memory.
- A6. Android account creation beyond the seeded `Cash` account is out of scope for this slice; the seed makes the app usable and account CRUD can follow.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | tracking | inline | in progress | issue #28, this document |
| T2 | S1-S3, S9 Android | delegated | done | Welcome/local profile/seed, 103 JVM tests, `make android-check` green |
| T3 | S4-S6 Android local calculations | delegated | done | `LocalLedgerRepository` + `LocalPeriods`, report/budget tests, YYYY-MM label |
| T4 | S10 Android connect/upload | delegated | done | `ConnectRepository` push-before-bootstrap, conflict stop, register fallback, tests |
| T5 | S1, S2, S8 desktop profile and routing | delegated | done | SQLite profile migration 3, native routing, welcome, session fallback, tests |
| T6 | S4-S6 desktop local calculations | delegated | done | `local-ledger.ts`, paged `local_list`, 600-row report/balance tests |
| T7 | S11 desktop connect/upload | delegated | done | `local_login`/`local_server_empty`/`local_upload`/`local_use_server`, conflict-safe upload, connect form |
| T8 | S12 docs, ADR and full verification | inline | done | commits 748f214 (Android), 02cf32a (desktop), this docs commit; `make check`, `cargo test`, `make android-check` green |

## Log

L1 (user, verbatim): "las versiones de escritorio y android deben poder funcionar de manera independiente
te lo digo ya que intente abrir la version de android y me pedia un ip(supongo que de una vps)"

L2 (user, verbatim): "si me parece bien procede"

L3 (agreed model, 2026-12-14): local-first clients with an optional server; when a local profile connects to an empty server account, the local data is uploaded instead of being replaced. A server that already has data is never overwritten without an explicit confirmation.

L4 (evidence, 2026-12-14): baseline `make check` green (60 py-core, 191 API, 78 CLI, 126 web), Android `assembleDebug + testDebugUnitTest` green. Server report and budget rules are in `services/reports.py` and `services/budgets.py`. Android has no account-creation UI, so the local seed is part of the standalone contract.

L5 (Android implementation, 2026-12-14): welcome, token-free local profile in `EncryptedSharedPreferences`, idempotent seed, Room-backed Home/Reports, local report/budget rules, corrected excluded label, connect/upload with push-before-bootstrap and a typed conflict stop, register fallback. `make android-check` green with 104 JVM tests. On a push conflict the conflicted batch is not applied to the outbox and the flow aborts before `markBootstrapComplete`/`SyncEngine.sync()`, so the local ledger stays editable and no bootstrap can drop the rejected row. The later-batch conflict test needed its fixture fixed: the first push batch is 100 mutations, so the test fills batch one with non-rejected rows and leaves 50 rejected rows for batch two. `MovesScreen` no longer shows "Pending sync" for local rows.

L6 (correction, 2026-12-14): `services/periods.py::month_label` returns `YYYY-MM`, not `MMMM YYYY`; the spec and the Android label follow the code. Desktop crate tests run from `apps/fin-desktop/src-tauri`, not `apps/fin-desktop`.

L7 (desktop implementation, 2026-12-14): SQLite schema 3 with a single profile row and a lazy server backfill for old installs; `local_init` seeds once through the normal write/outbox path; local routing is the default for a local profile; `/v1/accounts/balances`, `/v1/reports/monthly` and `/v1/budgets/status` are computed locally; the web reader pages `local_list` so a ledger over 500 rows is not truncated; `local_login`, `local_server_empty`, `local_upload` (push before bootstrap) and `local_use_server` implement connect/upload; an upload conflict aborts before bootstrap; a server profile with no restored session renders the device copy with a notice. Verified: `npm run typecheck && npm run test` 186 web tests, `cargo test` lib 76 + bin 59 (+1 ignored), `make check` green, `make android-check` 104 tests.

L8 (close, 2026-12-14): work-unit commits 748f214 (Android) and 02cf32a (desktop) on `main`; this docs commit carries the ADR, guide, README/ROADMAP/evidence updates and this document. `make check` green (60 py-core + 191 API + 78 CLI + 186 web), `cargo test` 76 lib + 59 bin (+1 ignored), `make android-check` 104 JVM tests, `git diff --check` clean. Not pushed; the issue #28 stays open until the commits are published.
