# Fin

Tus finanzas personales en todos tus dispositivos, con sincronización propia y una VPS que puedes levantar con un comando.

[![CI](https://github.com/artur282/fin/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/artur282/fin/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Status: Phase 1](https://img.shields.io/badge/status-phase%201%20%C2%B7%20local--first-yellow)](ROADMAP.md)

> **Status: Phase 1, local-first and hardening slices landed on `main`.** The API, the web
> client, the `fin` CLI and its MCP stdio proxy cover auth with rate limiting and
> password/email recovery, accounts, categories, transactions, server-authoritative sync,
> subscriptions, budgets, goals, monthly reports and cashflow forecast with manual FX
> conversion, CSV/PDF imports including scanned-PDF OCR, and an optional AI gateway with cost
> caps, usage ledger, master-key rotation and receipt OCR. A Docker Compose deployment exists.
> Android and the Tauri 2 desktop shell also work with no server: first run offers **Use on
> this device** (a SQLCipher-encrypted local Room/SQLite ledger with seeded accounts and
> categories, account CRUD on Android, FX mirrors/conversion, encrypted backups and
> keyring-backed desktop credentials; Android local profiles compute the full feature set —
> budgets, goals, subscriptions, forecast, CSV/PDF imports, planning framework, receipt OCR,
> linked transfers, learned categorization rules, AI Ask/summary/anomalies and framework
> parsing — on the device with the user's own provider key; server profiles add export,
> device management and password reset) or **Connect to a server**; the browser and
> server-profile paths keep the existing API behavior, and browser offline support is
> the app shell only. Latest tagged release:
> `v0.14.2`; features below reflect the release.

## Why Fin

Personal finance is fragmented across a bank app, a spreadsheet, a subscriptions list and a mental note about the rent. Fin is a self-hosted, multi-platform workspace for accounts, transactions, categories, budgets, goals, subscriptions, reports and a cashflow forecast. It is designed for people who move between EUR, USD and VES, and for anyone who wants their financial data on a server they control.

The product rules are deliberately boring:

- The deterministic core works without an AI key.
- Money is stored as integer minor units plus an ISO-4217 currency; never as a float. FX
  conversion uses manual per-user rates in integer micros with explicit as-of dates.
- The server is the source of truth; clients keep an outbox and sync through a monotonic change log.
- Every AI feature is optional and brings its own provider key.
- No bank connections in v1. No tax advice. No invented metrics.

## What works today

**`apps/fin-api`** — FastAPI + SQLAlchemy 2 async + PostgreSQL:

- Argon2id passwords, 15-minute JWT access tokens, opaque refresh tokens with rotation and reuse detection, device list and revocation, and an httpOnly refresh cookie for the web. Single-process in-memory rate limiting on auth routes, single-use SHA-256 password-reset and email-verification tokens, console/SMTP mailer, generic recovery responses, reset revokes devices/refresh tokens, and `DELETE /v1/me` clears the cookie (#51). User profile settings include `preferred_language` (`en`/`es`) and first-run `onboarding_completed` state, persisted with `PATCH /v1/me`; existing accounts were backfilled as completed (#90).
- Accounts, hierarchical categories and transactions with integer minor units, optimistic `version`, soft delete, filters and cursor pagination.
- Server-authoritative sync: `push` with idempotency by `mutation_id` and explicit conflicts, `pull` with a monotonic `seq` cursor, and `bootstrap` snapshots.
- One mutation service for REST and sync, so every write appends to the change log (ADR 0002).
- Subscriptions detected deterministically from recurring expenses (cadence, next renewal, confidence) with detected/confirmed/ignored/cancelled statuses.
- Budgets by category subtree or total, with 80%/100% alerts and rollover flag; goals with progress from a linked account balance.
- Per-user FX rates with an optional `source` label: `fx_rates` table, `/v1/fx-rates` CRUD, sync/bootstrap/export and integer-micros direct/reciprocal as-of conversion (round half away from zero, no floats). The web Settings FX card shows the default currency and the other currencies in use (accounts plus existing rates), offers one primary **Update online rates** action for those currencies against the keyless `open.er-api.com` endpoint (notice names saved and unavailable currencies), and a manual form anchored to the default currency (`From`, `Rate`, `To`, live `1 EUR = 1.08 USD` preview, Date/Source under More options) whose **Fetch online rate** fills one pair without saving; rates render as `1 EUR = 1.08 USD` with older dates collapsed, no raw micros, and saved online rows use source `open.er-api.com`; no background fetching and no automatic overwrite of manual rates (ADR 0009, #94, #104).
- Monthly report (income, expenses, net, top categories and counterparties, subscription total, budget variance) and cashflow forecast with an observed lower/upper band; both convert foreign rows with the selected currency and return additive `converted_transactions`, `excluded_transactions` and `applied_rates` metadata. Missing rates exclude rows and the note states that no FX rate applies (ADR 0003, ADR 0009).
- CSV and PDF import preview/commit with column mapping, per-row errors, duplicate detection, a stored file hash/format and idempotent re-commit (ADR 0004). `POST /v1/imports/infer-mapping` infers delimiter, columns and date format from headers and samples with deterministic rules first and optional AI fallback; the mapping supports opt-in counterparty normalization such as `MERPAGO*TIENDA` to `Tienda` (#65). A PDF with a text table is parsed directly; scanned PDFs without a text table fall back to bounded vision OCR (at most 10 rendered pages; PDF caps 50 pages, 1000 rows, 10,000 cells) when a vision-capable provider is configured, otherwise a typed error says OCR is required.
- Optional AI gateway: per-user providers with AES-256-GCM encrypted keys, a chat-style ask pipeline with history and image/PDF attachments (vision OCR + PDF text extraction), read-only tools (`recent_transactions`, `category_totals`, `budget_status`, `list_subscriptions`, `forecast`), validated citations and major-unit formatted amounts in context (#89). Ask never writes: it returns validated draft actions (`create_transaction` with duplicate warnings, `create_planned_event` with recurrence, `create_subscription` for recurring expenses or income, `create_goal`, `create_budget`, `create_account` for a new account/currency such as USDC and `create_category`) that the web shows with Confirm/Dismiss and saves through the existing REST endpoints; the Ask context includes goals and subscription direction (#101) plus planned events, investments, reminders, allocation and FX rates, and web/Android chat composers capture photos directly (camera dialog on web, FileProvider camera on Android) (#113). Receipt/transfer OCR (`POST /v1/ai/ocr`) detects `direction` (expense/income), so received bank transfers can be saved as income from `/receipts`. Deterministic-first categorization learns counterparty rules from manual corrections and supports bulk preview/apply, monthly narrative summaries with deterministic fallback, and typed errors (ADR 0005); integer-micros pricing with env overrides, additive `estimated_cost_micros`, per-request and daily cost caps with typed `cost_cap_exceeded`, persistent `ai_usage` ledger, metadata-stripped images with no storage, suggested categories and duplicate detection (#49, #50, #63, #64, #66, #68).
- Alembic migrations, a CLI (`serve`, `migrate`, `seed`, `rotate-master-key`), deterministic demo data and tests.
- Full JSON export of the seven financial entities (including `fx_rates`) and password-confirmed account deletion with FK cascade (#26).
- Local JSON backup and restore for Android and desktop profiles: `fin-backup-YYYY-MM-DD.json`, versioned and token-free, atomic destructive restore, plaintext v1 or optional passphrase-encrypted v2 AES-256-GCM envelope, 10 MiB cap (#42, #46).

**`apps/fin-web`** — React 19 + TypeScript + Vite + TanStack Query + Recharts + Tailwind:

- Login/register, forgot-password, reset-password and verify-email pages, and a one-time personal-instance registration flow (#88). New accounts land on the first-run guided setup tour (`/onboarding`) that records language (English/Español, bilingual tour copy), default currency, AI provider/API key (OpenCode default model `deepseek-v4.1-flash`, optional skip) and first account (optional skip), then marks onboarding complete; Settings can change preferred language/default currency and replay the tour. Device-only local profiles store completion/language in localStorage, change currency through the native profile and can configure an AI provider and key in the same tour (desktop local Ask works without a server; #90, #95). The default currency is only a default, never fixed: onboarding/Settings copy says so, and the transaction form lets each expense pick a currency from the active accounts and filters the account list to match (#91). Preferred language `es` localizes the whole web interface (including public auth pages after a saved preference, accessibility labels, dynamic/plural messages and document language/title) through a shared English→Spanish dictionary and pattern layer (#93); desktop uses the same web build.
- Dashboard with real monthly cashflow, accounts CRUD, categories, transactions with filters/create/edit/delete/transfers and "load more", subscriptions with manual recurring expense/income create + edit + direction (`POST /v1/subscriptions`, `direction`), local budget suggestions from three-month history, and settings with devices, backup, FX rates, preferences, resend verification and logout.
- Subscriptions, budgets, goals, monthly reports, forecast, CSV/PDF import and `/receipts` OCR flow (image preview, extracted fields, suggested category prefill, duplicate warning, account/category and confirm as an expense) backed by real API data; Imports can infer the column mapping and normalize counterparties; Budgets shows suggestions from recent spending; Reports shows deterministic anomaly alerts (duplicates, unusual amounts, subscription price changes) and an optional monthly narrative summary; Reports and Forecast offer currency selectors and conversion metadata (#63-#68).
- Señal design system: white paper, black ink and one signal red; Archivo, square 2 px surfaces, no shadows, a black desktop sidebar and a mobile bottom nav + drawer. Tokens live in [`design/senal/`](design/senal/).
- Ask is the default view at `/` (Dashboard lives at `/dashboard`) with an AI-chat composer: centered greeting with suggestion prompts when empty, a single Señal composer with camera and attach (+) buttons for photos/images/PDFs/text, removable attachment chips, an auto-growing textarea (Enter sends, Shift+Enter adds a new line), a provider/model selector when several providers are enabled, and a sticky composer at the bottom of the conversation; assistant answers render as chat messages with collapsible Sources/Context, the thread survives route changes within the session and New chat clears it. History is remembered for follow-ups, answers are citation-only, and draft action cards have Confirm/Dismiss with duplicate warnings and support account/category creation (#97, #113). In a desktop local profile Ask calls the configured provider directly (keys in the OS keyring, metadata in localStorage), builds context from the local ledger and validates citations/drafts locally; the sync bar and server-only nav items are hidden. AI settings default to OpenCode/`deepseek-v4.1-flash` with an enabled API key field, and local profiles never prompt to connect to a server (#95).
- Access token in memory only, refresh token in an httpOnly cookie, single refresh + retry on 401.
- PWA manifest with Señal colors and an app-shell service worker (`public/sw.js`, production-gated, network-first navigation fallback, cache-first static assets, `/v1`/`/health`/non-GET/cross-origin bypass, versioned cache, nginx `/sw.js` no-cache); browser offline data/auth is unchanged, so browser local data still requires the desktop native local mode. Unit tests cover the client and service worker rules. A GitHub latest-release check compares the release tag with the embedded app version, throttled in sessionStorage for 30 minutes, and shows a dismissible banner with release notes and a Reload button when a newer version exists; the desktop shell also polls the updater's `update_ready_version` command and shows a restart notice for the installed version.

**`apps/fin-cli`** — Typer + Rich + httpx:

- `fin login`/`logout` with the refresh token in the OS keyring, transparent rotation and a `FIN_CLI_*` fallback for CI.
- `accounts`, `transactions`, `subscriptions`, `budget status`, `fx list|add|remove`, `report`/`forecast` with `--currency`, `import` (CSV/PDF), `sync`, `providers`, `ask`, `ocr` and `categorize`.
- `--json` for scripts, stable exit codes 0/2/3/4/5 (3 includes AI unavailable, no vision provider and `cost_cap_exceeded`), and no token or AI key ever printed.
- `fin mcp` serves read tools and guarded write tools over stdio with JSON Schemas; write tools need `--allow-write` plus a confirmation.
- Unit tests cover auth, the API client, every command and the MCP tools; see [`docs/cli.md`](docs/cli.md) and [`docs/mcp.md`](docs/mcp.md).

**`apps/fin-android`** — Kotlin + Jetpack Compose + Room + WorkManager:

- Señal theme, login against the API with one-time owner registration status (`GET /v1/auth/registration-status`, create-owner mode when open, closed notice otherwise, #88/#91), access/refresh tokens in EncryptedSharedPreferences and a single mutex 401 refresh. First-run onboarding tour records language, default currency, AI provider/API key (OpenCode default `deepseek-v4.1-flash`, optional skip) and first account (optional skip), persisted via `PATCH /v1/me` for server profiles and in the local profile store for device profiles; Settings edits preferences and replays the tour (#90/#91). Preferred language `es` localizes the Compose UI through the shared dictionary/pattern text renderer, including onboarding, Settings, Moves, auth/registration and all More screens (#93).
- Room mirrors the seven sync entities including `fx_rates` (schema v4, adding category buckets, transaction `transferId`, subscription `direction`, goal `priority`, FX `source` and device-local planning/AI/import/framework tables); Moves lists, creates, edits and deletes offline through a coalesced outbox with pending markers and an explicit conflict dialog (Use server / Retry). Schema v2 persists the last sync error and Settings shows it. Accounts support All/Active/Archived filters and create/edit/archive/unarchive with API validation and outbox coalescing (#47).
- Local profile: first run offers **Use on this device** or **Connect to a server**. The local profile has no tokens, seeds one `Cash` account and seven categories in one Room transaction, reads Home/Reports from Room with the server's report rules (local FX conversion with the mirrored rates), and since #106/#107 runs the whole More tab and Reports AI cards (categories, budgets, goals with milestones, subscriptions with create/edit/direction and local detection, forecast, CSV/PDF imports with a local OCR fallback, plan, framework, receipt OCR, AI Ask/providers/summary/anomalies, learned categorization rules) plus linked transfers in Moves with no server; provider keys live only in Android Keystore-backed `EncryptedSharedPreferences`. Settings can connect to an empty server; the outbox is pushed before the bootstrap and a push conflict stops before any mirror change, and #107 uploads device-local transfers, planning settings/events/reminders/investments/milestones and AI providers (metadata + saved keys) before the bootstrap replace with resumable markers. Backups support optional encrypted v2 envelopes and include optional `fx_rates` and the new mirror fields.
- At-rest encryption: `fin.db` is always opened with SQLCipher (`net.zetetic:sqlcipher-android` 4.21.0; `libsqlcipher.so` ships in the APK) through Room's `SupportOpenHelperFactory`. A random 32-byte passphrase is stored only wrapped by the Android Keystore in EncryptedSharedPreferences (64-char hex; no user passphrase or biometric gate), and an existing plaintext `fin.db` migrates in place with raw `ATTACH`/`sqlcipher_export`/`DETACH`, preserving `user_version`, passing `PRAGMA cipher_integrity_check` and atomically replacing the file; no plaintext fallback. Losing the Keystore-wrapped key makes the database unreadable (no recovery key): restore an exported backup on cleared data or start fresh. The plaintext→encrypted migration runs in the instrumented suite (`connectedDebugAndroidTest`) and is green on the `lite_phone_37` emulator (API 37); physical-device verification is still pending (issue #16).
- **More** tab (server mode and local profiles since #106): Budgets (status incl. weekly, create/edit/delete, suggestions), Goals / savings plans (create/edit/delete with capped progress, linked-account balance, priority and required monthly), Subscriptions (list, Detect, manual create/edit with direction, Confirm/Ignore/Cancel/Delete), Forecast (3/6/12 months, optional currency), AI Ask (threaded chat with history, image/PDF attachments, draft action cards for transactions, recurring items, goals and budgets with Confirm/Dismiss and duplicate warnings, #89/#91/#101), AI providers (status, add/test/remove including OpenCode; keys never shown), Receipts (image OCR with direction expense/income, suggested category, duplicates and Create transaction, #89/#91), Imports (CSV and PDF mapping inference, preview, commit; local PDF text extraction and OCR fallback via pdfbox-android), Plan, Framework and Categories (create, rename, kind/bucket change and delete, learned rules list/delete, single/bulk AI categorization; #87/#91/#107). Moves adds linked transfers (create/delete, expense/income-style dual legs excluded from reports, TRANSFER badge) and a per-expense currency selector filtered to matching accounts (#91/#107). Settings in server profiles adds `/v1/export` download and device/session revocation; login adds forgot/reset password (#107). Reports adds the AI monthly summary and anomalies cards with AI explanation in both modes; local profiles compute all of it on the device with the configured local provider.
- **Financial framework and planning** (#82): USDC/USDT/BTC currency codes (3-10 uppercase alphanumeric) with wide columns and client validators; linked two-account transfers excluded from income/expense reports; planned/pending events with recurrence, scenarios, projection and plan-vs-real; weekly budgets, category needs/wants/savings buckets and 50/30/20 allocation with available pocket; goal priority, required monthly, buffer and milestones; emergency runway; reminders; investments; FX source labels; AI framework ingestion (`POST /v1/ai/framework/parse` uses the configured provider when it returns valid JSON and otherwise deterministic markdown rules, returns a draft with warnings, and `apply` creates accounts, categories, goal/milestones, planned events, investments, reminders and the FX conversion rate). Web adds Plan and Framework pages; Android adds Plan and Framework under More. Follow-up #83 completes the UI: web FX rates accept a source label and Goals manages milestones/priority; TransactionsPage includes a transfer form; Android Plan manages allocation settings, plan vs real, planned events (create/settle/post/delete), reminders and investments, and Framework apply lets you choose which sections to create.
- Server mode keeps WorkManager sync (6 h periodic + one-time on login/start, manual Sync now, backoff) and writes in Moves, accounts and FX rates trigger a sync; local mode runs no sync and hides sync-only labels. Home and Reports read Room locally and the API in server mode; Reports navigates months, FX rates can be edited, and amount/opening-balance fields show a formatted preview.
- Android 16/17 local network access: the manifest requests `ACCESS_LOCAL_NETWORK` (mandatory at targetSdk 37) and the login/connect screens request the runtime permission before calling a private-network URL (LAN or `10.0.2.2`); loopback and `localhost` do not need it. Release builds only permit HTTPS and require an explicit `https://` URL (no cleartext default; `-Pfin.apiBaseUrl=https://...` can prefill it); the debug build allows cleartext and defaults to `http://10.0.2.2:8000` for local development.
- `./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:assembleDebug` (JDK 21 + Android SDK 37); JVM unit tests (including database key lifecycle, hex/header detection, encrypted-backup vectors, session-scoped view models, FX edit and the feature view models for budgets, goals, subscriptions, forecast, AI, receipts and imports) and instrumented Room migration/persistence tests (`DatabaseEncryptionMigrationTest`, `MigrationTest`, `SyncErrorPersistenceTest`) cover the client; all pass on the `lite_phone_37` emulator (API 37). Runtime flows were verified on the same emulator: local mode, onboarding/sign-out, accounts, Moves offline create/edit/delete and sync, conflicts (Use server/Retry), Reports month/currency, FX add/edit, backup/restore v1/v2, connect/upload to an empty server, login validation and update check. A GitHub-release updater checks the latest APK, verifies SHA-256 and opens the Android installer (never silent); over-install requires the same signing key. Physical-device verification and release remain (issue #16).

**`apps/fin-desktop`** — Tauri 2 shell:

- Wraps the existing `apps/fin-web` build (Señal) in a native 1280x800 window with no UI duplication and no tray/appindicator/rsvg features.
- Build with `make desktop-install` once and `make desktop-build` against the Flatpak GNOME SDK WebKitGTK; on Windows `npm run build:win` in `apps/fin-desktop` produces the non-portable NSIS installer (`Fin_<version>_x64-setup.exe`, per-user install, unsigned Authenticode). Automatic updates from this repository's GitHub releases: Linux AppImage replaces in place and Windows launches the verified `*-setup.exe` with `/P /UPDATE /R` and exits; both require `SHA256SUMS` + `SHA256SUMS.sig` with Ed25519-signature and checksum verification, honor `FIN_DESKTOP_AUTO_UPDATE=0`, and skip dev/target builds; the bundled web shell polls the updater's `update_ready_version` command and shows a dismissible restart notice once a new version is installed; `FIN_DESKTOP_WEB_URL` loads a self-hosted web origin for same-origin API/cookies (unset uses the bundled web build). The native SQLite mirror (schema v7 with `fx_rates.source`, 3-10 character currency codes, category buckets, transaction `transfer_id`, weekly budgets, goal priority and subscription `direction`) is the default data source in local mode and is always SQLCipher-encrypted at rest (`rusqlite` `bundled-sqlcipher`): key custody is `FIN_DESKTOP_DB_KEY` (64 hex) → OS keyring `fin-desktop`/`database-key` → `<db>.key` file (32 random bytes as hex, atomic write, 0600; a keyring/key-file mismatch is a typed conflict, an available keyring adopts an existing key file and a keyring write failure falls back to the key file), with typed missing/wrong/invalid-key errors and no plaintext fallback; an existing plaintext `fin.db` migrates in place via `ATTACH`/`sqlcipher_export` with a keyed integrity check and atomic replacement, preserving the original on failure. It provides a first-run welcome, an idempotent seeded ledger, local balances/reports/budget status with FX conversion, online FX lookup from the shared web card, local Ask with provider keys in the OS keyring (`local_ai_save_secret`, `local_ai_delete_secret`, `local_ai_chat`, `local_ai_probe`), paged reads and an optional connect/upload to an empty server. Desktop server credentials persist in the OS keyring (refresh token + base URL/email; access token memory-only; restore/rotate/logout/clear; typed memory-only fallback when the keyring is unavailable, never plaintext); a server profile with no restored session falls back to the device copy with a notice. Local backups support optional v2 encryption with a passphrase. The outbox, sync engine (bootstrap/push/pull with conflict capture), HTTP client, Tauri command layer with optimistic offline writes, sync bar, conflict UI and the offline-first web data layer remain: when a server profile is offline, reads come from the mirror and writes queue in the outbox. The runtime helper path (`WEBKIT_EXEC_PATH`) remains environmental (#27).

**`deploy/fin`** — optional self-hosting stack: Docker Compose with PostgreSQL 16, the API, the web app, Caddy TLS and a nightly `pg_dump` backup service with retention. The API image runs migrations before serving. Smoke-tested locally and on a borrowed VPS (isolated Compose project, Caddy internal TLS, migrations, register/login, CRUD, export, Secure cookie, backup/restore and full cleanup; [docs/deploy-local.md](docs/deploy-local.md)); permanent VPS/public DNS/TLS/Cloudflare Tunnel are out of scope.

**Local-first mode** — Android and the desktop shell start without a server. A local profile keeps the ledger in a SQLCipher-encrypted Room/SQLite database (seven sync entities including `fx_rates`; ADR 0010), seeds a usable starter set, supports Android account CRUD, computes balances/reports/budget status with the server rules including integer-micros FX conversion, offers optional passphrase-encrypted backups, and never needs a URL or account. On Android, local profiles also run the full More feature set, Reports AI cards and linked transfers on the device and upload their device-local planning/AI data on connect (#106/#107). On desktop, server credentials persist in the OS keyring once connected. The server becomes optional sync: connecting an empty server uploads the local outbox first; a server with data is never overwritten without an explicit destructive confirmation. The browser PWA service worker only caches the app shell; browser offline data still requires the desktop native local mode. See [`docs/local-first.md`](docs/local-first.md), [ADR 0007](docs/decisions/0007-local-first-clients.md), [ADR 0008](docs/decisions/0008-local-backup-restore.md), [ADR 0009](docs/decisions/0009-multi-currency-fx.md) and [ADR 0010](docs/decisions/0010-database-encryption-at-rest.md).

**`packages/py-core`** — the shared core: configuration, provider catalog and adapters (including multimodal image attachments), integer-micros pricing and cost estimates, secret store, typed errors, MCP stdio kit, CLI kit, money, UUIDv7 and redacted JSON logging.

## Quick start

No server needed: install the Android APK or build the desktop app and choose
**Use on this device**. The local profile seeds a starter ledger and works offline. The
quick start below is the server/web path.

Local development:

```bash
make db-up          # disposable PostgreSQL 16 on 127.0.0.1:55432
make install        # py-core + fin-api + fin-cli dependencies
make web-install    # fin-web dependencies

cd apps/fin-api
uv run fin-api migrate
uv run fin-api seed
uv run fin-api serve            # http://127.0.0.1:8000/docs

cd ../fin-web
npm run dev                     # http://127.0.0.1:5173
```

Log in with `demo@example.com` / `demo-password-123` after seeding.

Use the CLI against the same API:

```bash
cd apps/fin-cli
uv run fin login --api-url http://127.0.0.1:8000
uv run fin accounts list
uv run fin fx add USD EUR --rate 0.92 --date 2026-12-14
uv run fin report --month 2026-12 --currency EUR
uv run fin ocr receipt.png
uv run fin mcp
```

Full check (py-core + API + CLI + web):

```bash
make check
```

## Configuration

The API reads `FIN_*` environment variables (or a local `.env`; never commit it). Key
settings are `FIN_DATABASE_URL`, `FIN_JWT_SECRET` (at least 32 characters in production),
`FIN_CORS_ORIGINS`, `FIN_MASTER_KEY` (base64 32 bytes for AI provider secrets),
`FIN_AI_MAX_COST_MICROS_PER_REQUEST` and `FIN_AI_DAILY_COST_CAP_MICROS` (integer micros;
0 disables), `FIN_AI_PRICING`, `FIN_MAILER_BACKEND`/`FIN_SMTP_*`, `FIN_WEB_BASE_URL`,
`FIN_EMAIL_VERIFICATION_REQUIRED` (default `false`) and `FIN_RATE_LIMIT_*`. The full
reference with safe defaults lives in [`docs/deploy-local.md`](docs/deploy-local.md); AI
pricing, caps, OCR and rotation are in [`docs/ai.md`](docs/ai.md).

Rotate stored AI provider secrets transactionally without printing keys:

```bash
cd apps/fin-api
export FIN_MASTER_KEY_NEW="$(openssl rand -base64 32)"
uv run fin-api rotate-master-key   # reads FIN_MASTER_KEY and FIN_MASTER_KEY_NEW
# then set FIN_MASTER_KEY to the new value, restart the API and remove FIN_MASTER_KEY_NEW
```

## Demo

From a clean checkout with dependencies installed:

```bash
make install
make web-install
make demo-reset
```

The demo drops and recreates a disposable `fin_demo` database, seeds deterministic
data and serves the web at <http://127.0.0.1:5173> and the API docs at
<http://127.0.0.1:8000/docs>. Log in with `demo@example.com` / `demo-password-123`.
The [60-second tour](docs/demo.md) walks through every screen; the measured numbers
are in [docs/evidence.md](docs/evidence.md). A recorded run is in
[`docs/demo.webm`](docs/demo.webm) (58.92 s, 5.7 MB).

## Screenshots

| Dashboard | Monthly report |
|---|---|
| ![Dashboard](docs/screenshots/dashboard.png) | ![Monthly report](docs/screenshots/reports.png) |

| Imports preview | Ask (mock provider) |
|---|---|
| ![Imports](docs/screenshots/imports.png) | ![Ask](docs/screenshots/ask.png) |

| Mobile dashboard | Mobile menu |
|---|---|
| ![Mobile dashboard](docs/screenshots/mobile-dashboard.png) | ![Mobile menu](docs/screenshots/mobile-drawer.png) |

More screens in [docs/screenshots/](docs/screenshots/): transactions, subscriptions,
budgets, goals, forecast and AI settings. See the
[reviewer guide](docs/reviewer-guide.md).

Deployment stack:

```bash
cd deploy/fin
cp .env.example .env            # fill DOMAIN, POSTGRES_PASSWORD, FIN_JWT_SECRET, FIN_MASTER_KEY
docker compose up -d --build
```

Caddy obtains TLS for `DOMAIN`; the API is reachable at `https://$DOMAIN/v1`. Read
[`deploy/fin/README.md`](deploy/fin/README.md) for backup, restore and upgrade.

## Product plan

The complete working plan lives in [`docs/plans/`](docs/plans/):

- [`02-fin.md`](docs/plans/02-fin.md) — users, features, data model, sync protocol, API, web, desktop, Android, VPS, AI, MCP, CLI, security, testing and milestones.
- [`00-shared-platform.md`](docs/plans/00-shared-platform.md) — conventions, provider registry, MCP, CLI, security, testing and documentation standards.
- [`04-roadmap.md`](docs/plans/04-roadmap.md) — phase order, dependencies, pre-flight cut and decision gates.
- [`portfolio-2027.md`](docs/plans/portfolio-2027.md) — the two-product portfolio and the market evidence.
- [`IMPLEMENTATION-NOTE.md`](docs/plans/IMPLEMENTATION-NOTE.md) — why this repository is standalone and where the shared core lives.

Project documentation:

- [`docs/demo.md`](docs/demo.md) — the 60-second tour and the seeded numbers.
- [`docs/evidence.md`](docs/evidence.md) — measured tests, CI, seed counts and screenshots.
- [`docs/reviewer-guide.md`](docs/reviewer-guide.md) — a ten-minute review path.
- [`docs/ai.md`](docs/ai.md) — AI providers, ask/categorize, OCR, cost caps, pricing, rotation and security.
- [`docs/cli.md`](docs/cli.md) — `fin` commands, FX rates, OCR, imports and exit codes.
- [`docs/local-first.md`](docs/local-first.md) — local profiles, FX conversion, backups, keyring credentials, SQLCipher database encryption and PWA shell scope.
- [`docs/deploy-local.md`](docs/deploy-local.md) — Compose smoke test and the `FIN_*` environment reference.
- [`docs/learning/`](docs/learning/) — two Spanish notes on server-authoritative sync and integer money.

Architecture decisions live in [`docs/decisions/`](docs/decisions/) (ADRs 0001–0010).

## Architecture

    Android (Kotlin/Compose, SQLCipher Room) ────┐
    Tauri desktop (Rust/SQLCipher, sync engine) ─┼── HTTPS ── FastAPI ── PostgreSQL 16
    Web PWA (React/TypeScript) ──────────────────┘             │
                                                              ├── change log (sync)
                                                              ├── AI gateway (optional)
                                                              ├── MCP stdio proxy (fin mcp)
                                                              └── Caddy + Docker Compose on a VPS

Sync is server-authoritative: every mutation is appended to a change log, `push` is idempotent by `mutation_id`, `pull` uses a monotonic cursor, and a stale `base_version` produces a visible conflict. It is not a CRDT: finance needs auditability and deterministic resolution.

## Repository layout

    Fin/
      apps/fin-api/           FastAPI service: auth, domain, sync, reports, imports, migrations
      apps/fin-cli/           Typer CLI + MCP stdio proxy
      apps/fin-android/       Kotlin + Compose + Room client (local profile, offline Moves/accounts, sync)
      apps/fin-desktop/       Tauri 2 shell wrapping the fin-web build (SQLite mirror, keyring creds)
      apps/fin-web/           React PWA: dashboard, accounts, transactions, reports, imports, receipts
      deploy/fin/             Docker Compose, Caddyfile, backup script
      packages/py-core/       Shared Python core (provider registry, pricing, MCP kit, CLI kit)
      docs/plans/             Complete product and platform plan
      docs/decisions/         Architecture decision records 0001-0010
      docs/learning/          Two Spanish learning notes
      docs/screenshots/       Real seeded desktop and mobile screenshots
      design/                 Five design directions; Señal tokens in design/senal/
      odd/tasks/              Implementation tracking for the active feature
      .github/                CI, release, Dependabot and issue/PR templates
      ROADMAP.md              Now / Next / Later
      Makefile                install, db, lint, type, test, build

## Requirements

- Python 3.12 and [uv](https://docs.astral.sh/uv/)
- Node.js 24 and npm
- Docker (PostgreSQL for the tests and the deployment stack)
- GNU Make

## Development

    make db-up       # disposable PostgreSQL for the API tests
    make install     # py-core venv + fin-api and fin-cli uv environments
    make web-install # fin-web dependencies
    make check       # py-core, fin-api, fin-cli and fin-web checks
    make check-all   # check + Android assembleDebug and unit tests
    make build       # wheels/sdist for py-core, fin-api and fin-cli

The API tests run against PostgreSQL, not SQLite, because production uses JSONB and
partial unique indexes. `FIN_TEST_DATABASE_URL` overrides the default test database.

See [`CONTRIBUTING.md`](CONTRIBUTING.md) for the issue-first workflow and commit conventions.

## CI and releases

- Every push and pull request to `main` runs seven jobs: py-core (ruff, mypy, pytest, build), fin-api (ruff, mypy, pytest against PostgreSQL 16, build), fin-cli (ruff, mypy, pytest, build), fin-web (typecheck, Vitest, build), fin-android (assembleDebug, unit tests), fin-desktop (Tauri build with WebKitGTK) and workflow-lint. Audit steps run `pip-audit` 2.10.1 for py-core/API/CLI, `npm audit --audit-level=high` for web and desktop (including dev dependencies) and the RustSec audit check on desktop; workflow actions are pinned to commit SHAs.
- Dependabot covers pip (py-core/API/CLI), npm (web and desktop), cargo (desktop), Docker (API/web), GitHub Actions and Gradle (Android). Dependency policy tests validate manifest bounds and tracked lock files across py-core/API/CLI using packaging versions/specifiers.
- Releases are tag-driven (`v*`). The workflow builds the py-core wheel and sdist, the Ed25519-signed AppImage, the Windows NSIS installer and the keystore-signed Android APK, merges `SHA256SUMS`, signs the merged file and publishes a GitHub release. Latest tagged release: `v0.14.2`.
- Branch protection blocks force pushes and deletion; it does not force pull requests for this personal repository.

## Security and privacy

- No API keys in the repository, configuration files, logs or tests.
- Passwords use Argon2id; refresh tokens are stored hashed, rotated and revoked on reuse.
- Auth routes have a single-process in-memory rate limiter (typed `rate_limited`, HTTP 429); refresh has its own higher default budget (`FIN_RATE_LIMIT_REFRESH_REQUESTS=120`) so SPA reloads do not lock out the session while login/register stay at 20/min. Password-reset and email-verification tokens are single-use SHA-256 hashes with generic responses. Password reset revokes devices and refresh tokens and clears the cookie; `DELETE /v1/me` clears the refresh cookie. Email verification is opt-in (`FIN_EMAIL_VERIFICATION_REQUIRED=false` by default).
- The web client keeps the access token in memory and the refresh token in an httpOnly cookie.
- AI provider keys are encrypted with AES-256-GCM under `FIN_MASTER_KEY`; they are never returned, logged or stored in clear text. Cost caps reject over-cap calls before provider access, usage is recorded in the `ai_usage` ledger with deterministic estimates, OCR strips image metadata and never stores uploaded images, and `fin-api rotate-master-key` re-encrypts provider secrets transactionally with counts-only output.
- Local backups are plaintext v1 by default; with a passphrase they use the portable v2 AES-256-GCM envelope (PBKDF2-HMAC-SHA256, 600000 iterations, 16-byte salt, 12-byte nonce, AAD `fin-local-backup:v2`, standard base64 `ciphertext||tag`, 10 MiB cap). The passphrase is never stored; wrong passphrases return a typed error. Backups are encrypted separately from the database at rest and never include the database key. Desktop server credentials live in the OS keyring (refresh token + base URL/email; access token memory-only; no plaintext fallback; typed memory-only fallback when the keyring is unavailable).
- Local Android Room and desktop SQLite databases are encrypted at rest with SQLCipher (ADR 0010). Desktop key custody is `FIN_DESKTOP_DB_KEY` (64 hex, explicit override) → OS keyring `fin-desktop`/`database-key` → per-database `<db>.key` file (32 random bytes as hex, atomic write, 0600 on Unix); a keyring/key-file mismatch is the typed `KeySourceConflict`, an available keyring adopts an existing key file and a keyring write failure falls back to the key file. Android stores a random 32-byte passphrase only wrapped by the Android Keystore in EncryptedSharedPreferences (64-char hex; `libsqlcipher.so` ships in the APK). Wrong, missing or malformed keys are typed and never fall back to plaintext or delete data; existing plaintext databases migrate in place only after a verified encrypted copy, with `PRAGMA integrity_check`/`cipher_integrity_check` and atomic replacement. Server PostgreSQL volumes/dumps are not encrypted at rest; protect the host and dump storage. Provider blobs stay encrypted inside dumps without the master key.
- Logs redact bearer tokens and common key/value secret shapes.
- Dependencies are audited in CI and tracked by Dependabot; workflow actions are pinned to commit SHAs.
- The deployment keeps PostgreSQL unexposed, runs Caddy with TLS and security headers, and backs up nightly.
- Report a vulnerability through [GitHub private advisory](https://github.com/artur282/fin/security/advisories/new), never in a public issue.

## Limitations

- **Database encryption and key loss:** local Android and desktop databases are SQLCipher-encrypted at rest (ADR 0010), but there is no recovery key or key-reset UI: losing every desktop key source (keyring entry, `<db>.key` file and any `FIN_DESKTOP_DB_KEY` override) or the Android Keystore-wrapped key (cleared app data, Keystore reset or device restore) makes the encrypted database unreadable — restore an exported backup on cleared data or start fresh. The desktop `<db>.key` fallback is weaker custody than the OS keyring (key material on the same disk, readable by the same user or a data-directory copy), and `FIN_DESKTOP_DB_KEY` is visible in the process environment while set. Android has no user passphrase or biometric gate. SQLCipher adds native dependencies (system OpenSSL on Unix desktop and a statically linked vendored OpenSSL in the Windows desktop build; `libsqlcipher.so` in the APK, increasing APK size). Server PostgreSQL volumes/dumps remain unencrypted at rest; protect the host and backup storage. Local backup encryption is optional (v1 plaintext remains the default), backups never include the database key, and without a passphrase backup files are readable by anyone.
- **PWA offline scope:** the service worker caches the app shell only. Browser offline data/auth is unchanged, so browser local data still requires the desktop native local mode; API responses, tokens and financial data are never cached by the service worker.
- **AI/OCR:** there are no embeddings. Cost figures are deterministic estimates from the local pricing catalog, not provider invoices or billing reconciliation. Receipt OCR requires a vision-capable provider (or the test `mock` provider); scanned-PDF OCR renders at most 10 pages within the PDF caps (50 pages, 1000 rows, 10,000 cells) and images are not stored. CI and demos use the deterministic `mock` provider; real providers require a key and network.
- **FX rates:** rates are user-managed with optional explicit online lookup from `open.er-api.com` (no background sync, automatic overwrite, historical import or triangulation beyond direct/reciprocal lookup). A missing rate excludes the row and counts it as excluded. The dashboard's six-month cashflow is still base-currency only; FX conversion is in Reports, budgets and forecast (and local Android/desktop report/budget views).
- **Auth/multi-user:** email verification is opt-in (`FIN_EMAIL_VERIFICATION_REQUIRED=false` default); production delivery requires SMTP and the default console mailer suppresses message bodies. `UserOut` does not expose `email_verified_at`, so Settings can resend verification but does not display verification status. Rate limiting is an in-memory, single-process limiter keyed by the ASGI peer address; each worker or replica keeps its own counters and `X-Forwarded-For` is not trusted.
- **Android:** JVM tests cover account CRUD, offline Moves, schema v2/v3, encrypted backup v2, sync and the database key lifecycle/plaintext-header detection; instrumented Room migration/persistence tests cover earlier schema behavior, and the SQLCipher plaintext→encrypted migration instrumented test compiles but has not run on a device or emulator yet. Earlier runtime flows (login, local mode, Home, account detail, Moves, move detail, offline create/sync, Reports, Settings, WorkManager) were verified on the `lite_phone_37` emulator before the encryption slice. Physical-device verification and a signed release remain (issue #16); the GitHub-release updater verifies the APK checksum and opens the installer, but over-install needs the same signing key and the install flow was not exercised on a device. Categories, subscriptions, budgets and goals are editable mirrors on Android (schema v5 with category rules and upload markers, outbox coalescing; #106/#107), and local profiles also keep device-local planning, framework, AI-provider, categorization-rule, transfer and CSV/PDF-import tables; accounts can be archived but not deleted on device; full account deletion and transfer editing remain unavailable on Android, while transfers, PDF imports, learned category rules, goal milestones, server export, devices and password reset are implemented (#107).
- **Desktop:** the Tauri 2 shell wraps the web UI, auto-updates from GitHub releases (Linux AppImage in place; Windows runs the verified NSIS `*-setup.exe` installer; `SHA256SUMS` + `SHA256SUMS.sig` Ed25519-signature- and checksum-verified), loads a configurable self-hosted origin and has the SQLite mirror/outbox/sync/conflict foundation, local profile, FX mirrors, encrypted backup option, keyring server credentials with a typed memory-only fallback, offline write commands, sync bar, conflict UI and offline-first web data layer. The supported Windows package is the non-portable NSIS installer (unsigned Authenticode, so SmartScreen may warn); the release artifacts are signed with a user-owned key, running the Linux build needs the SDK WebKit helper path, and a signed `.deb` package is not built. Credentials are never written to plaintext files or SQLite. The SQLCipher ledger opens only with its keyring entry, `<db>.key` file or `FIN_DESKTOP_DB_KEY` override (ADR 0010).
- Local-first limits: one profile per install; upload requires an empty server account; local backups replace rather than merge; server profiles keep using the server export. Android local profiles compute forecast, CSV/PDF imports, receipt OCR, subscription detection, linked transfers (create/delete), learned categorization rules, goal milestones, the planning framework (allocation, events, scenarios, runway, reminders, investments), budget suggestions, report anomalies, AI Ask/providers, monthly summary and framework parsing on the device with the user's provider key in Keystore-backed storage, and upload their device-local transfers/planning/AI-provider rows when connecting to an empty server (framework documents and import preview history stay device-local); desktop local Ask works with the user's provider key in the OS keyring. Web/desktop local profiles still treat forecast, imports, receipt OCR, planning, subscription detection and server-only AI endpoints as server features and show a localized device-only notice there. Full account deletion, transfer editing and framework/import-history sync remain outside the Android/local feature set. Local mode never asks to connect to a server: unavailable features say they are not available on this device, the sync bar is hidden, and Ask is the default view on desktop.
- **Self-hosting/demo:** the 60-second demo is local and seeded; there is no hosted demo. The Compose stack is an optional self-hosting path, validated with `docker compose config`, image builds, a local smoke test and a borrowed-VPS smoke test (Caddy internal TLS, migrations, auth/CRUD/export, backup/restore, full cleanup). Permanent VPS hosting, public DNS/TLS, Cloudflare Tunnel and a hosted demo are out of scope.
- The provider catalog is a starting point, not a live model registry.
- The Python core lives in `packages/py-core`; product code must never leak into it.

## License

MIT. See [`LICENSE`](LICENSE).
