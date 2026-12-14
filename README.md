# Fin

Tus finanzas personales en todos tus dispositivos, con sincronización propia y una VPS que puedes levantar con un comando.

[![CI](https://github.com/artur282/fin/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/artur282/fin/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Status: Phase 1](https://img.shields.io/badge/status-phase%201%20%C2%B7%20api%20%2B%20web-yellow)](ROADMAP.md)

> **Status: Phase 1.** The API, the web client, the `fin` CLI and its MCP stdio proxy cover
> auth, accounts, categories, transactions, server-authoritative sync, subscriptions, budgets,
> goals, monthly reports, cashflow forecast, CSV and text-based PDF imports. An optional AI
> gateway covers provider configuration, ask and categorization. A Docker Compose deployment
> exists. Android and the Tauri 2 desktop shell also work with no server: first run offers
> **Use on this device** (a local Room/SQLite ledger with seeded accounts and categories, local
> Home/Reports and optional connect/upload) or **Connect to a server**; the browser and
> server-profile paths keep the existing API behavior. Scanned-PDF OCR is not built yet.

## Why Fin

Personal finance is fragmented across a bank app, a spreadsheet, a subscriptions list and a mental note about the rent. Fin is a self-hosted, multi-platform workspace for accounts, transactions, categories, budgets, goals, subscriptions, reports and a cashflow forecast. It is designed for people who move between EUR, USD and VES, and for anyone who wants their financial data on a server they control.

The product rules are deliberately boring:

- The deterministic core works without an AI key.
- Money is stored as integer minor units plus an ISO-4217 currency; never as a float.
- The server is the source of truth; clients keep an outbox and sync through a monotonic change log.
- Every AI feature is optional and brings its own provider key.
- No bank connections in v1. No tax advice. No invented metrics.

## What works today

**`apps/fin-api`** — FastAPI + SQLAlchemy 2 async + PostgreSQL:

- Argon2id passwords, 15-minute JWT access tokens, opaque refresh tokens with rotation and reuse detection, device list and revocation, and an httpOnly refresh cookie for the web.
- Accounts, hierarchical categories and transactions with integer minor units, optimistic `version`, soft delete, filters and cursor pagination.
- Server-authoritative sync: `push` with idempotency by `mutation_id` and explicit conflicts, `pull` with a monotonic `seq` cursor, and `bootstrap` snapshots.
- One mutation service for REST and sync, so every write appends to the change log (ADR 0002).
- Subscriptions detected deterministically from recurring expenses (cadence, next renewal, confidence) with detected/confirmed/ignored/cancelled statuses.
- Budgets by category subtree or total, with 80%/100% alerts and rollover flag; goals with progress from a linked account balance.
- Single-currency monthly report (income, expenses, net, top categories and counterparties, subscription total, budget variance) and a cashflow forecast with an observed lower/upper band (ADR 0003).
- CSV and text-based PDF import preview/commit with column mapping, per-row errors, duplicate detection, a stored file hash/format and idempotent re-commit (ADR 0004). Scanned PDFs return a clear "OCR not supported" error.
- Optional AI gateway: per-user providers with AES-256-GCM encrypted keys, a bounded ask pipeline with validated citations and deterministic-first categorization (ADR 0005).
- Alembic migrations, a CLI (`serve`, `migrate`, `seed`), deterministic demo data and 191 tests.
- Full JSON export of the six financial entities and password-confirmed account deletion with FK cascade (#26).
- Local JSON backup and restore for Android and desktop profiles:
  `fin-backup-YYYY-MM-DD.json`, versioned and token-free, atomic destructive
  restore, plaintext file warning and a 10 MiB cap (#42).

**`apps/fin-web`** — React 19 + TypeScript + Vite + TanStack Query + Recharts + Tailwind:

- Login/register, dashboard with real monthly cashflow, accounts CRUD, transactions with filters and "load more", and settings with devices and logout.
- Subscriptions, budgets, goals, monthly reports, forecast and CSV/PDF import screens backed by real API data.
- Señal design system: white paper, black ink and one signal red; Archivo, square 2 px surfaces, no shadows, a black desktop sidebar and a mobile bottom nav + drawer. Tokens live in [`design/senal/`](design/senal/).
- Ask page with provider status, citation-only answers and AI settings; stored keys are never rendered.
- Access token in memory only, refresh token in an httpOnly cookie, single refresh + retry on 401.
- PWA install metadata (no service worker yet) and 186 unit tests.

**`apps/fin-cli`** — Typer + Rich + httpx:

- `fin login`/`logout` with the refresh token in the OS keyring, transparent rotation and a `FIN_CLI_*` fallback for CI.
- `accounts`, `transactions`, `subscriptions`, `budget status`, `report`, `forecast`, `import` (CSV/PDF), `sync`, `providers`, `ask` and `categorize`.
- `--json` for scripts, stable exit codes 0/2/3/4/5, and no token or AI key ever printed.
- `fin mcp` serves read tools and guarded write tools over stdio with JSON Schemas; write tools need `--allow-write` plus a confirmation.
- 78 tests across auth, the API client, every command and the MCP tools; see [`docs/cli.md`](docs/cli.md) and [`docs/mcp.md`](docs/mcp.md).

**`apps/fin-android`** — Kotlin + Jetpack Compose + Room + WorkManager:

- Señal theme, login against the API, access/refresh tokens in EncryptedSharedPreferences and a single mutex 401 refresh.
- Room mirrors the six sync entities; Moves lists, creates, edits and deletes offline through a coalesced outbox with pending markers and an explicit conflict dialog (Use server / Retry). Schema v2 persists the last sync error and Settings shows it.
- Local profile: first run offers **Use on this device** or **Connect to a server**. The local profile has no tokens, seeds one `Cash` account and seven categories in one Room transaction, and reads Home/Reports from Room with the server's report rules. Settings can connect to an empty server; the outbox is pushed before the bootstrap and a push conflict stops before any mirror change.
- Server mode keeps WorkManager sync (6 h periodic + one-time on login/start, manual Sync now, backoff); local mode runs no sync. Home and Reports read Room locally and the API in server mode.
- `./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:assembleDebug` (JDK 21 + Android SDK 37); 104 JVM tests and 2 instrumented Room migration/persistence tests. Runtime verified on the `lite_phone_37` emulator (login, local mode, Home, account detail, Moves, move detail, offline create/sync, Reports, Settings, WorkManager). A GitHub-release updater checks the latest APK, verifies SHA-256 and opens the Android installer (never silent); over-install requires the same signing key. A physical device remains (issue #16).

**`apps/fin-desktop`** — Tauri 2 shell:

- Wraps the existing `apps/fin-web` build (Señal) in a native 1280x800 window with no UI duplication and no tray/appindicator/rsvg features.
- Build with `make desktop-install` once and `make desktop-build` against the Flatpak GNOME SDK WebKitGTK; automatic updates from this repository's GitHub releases (AppImage + `SHA256SUMS` + `SHA256SUMS.sig`, `FIN_DESKTOP_AUTO_UPDATE=0` opt-out, Ed25519-signature- and checksum-verified); `FIN_DESKTOP_WEB_URL` loads a self-hosted web origin for same-origin API/cookies (unset uses the bundled web build). The native SQLite mirror is the default data source in local mode: a first-run welcome, an idempotent seeded ledger, local balances/reports/budget status, paged reads and an optional connect/upload to an empty server; a server profile with no restored session falls back to the device copy with a notice. The outbox, sync engine (bootstrap/push/pull with conflict capture), HTTP client, Tauri command layer with optimistic offline writes (76 lib + 59 bin tests), sync bar, conflict UI and the offline-first web data layer remain: when a server profile is offline, reads come from the mirror and writes queue in the outbox. The runtime helper path (`WEBKIT_EXEC_PATH`) remains environmental (#27).

**`deploy/fin`** — optional self-hosting stack: Docker Compose with PostgreSQL 16, the API, the web app, Caddy TLS and a nightly `pg_dump` backup service with retention. The API image runs migrations before serving. Smoke-tested locally and on a borrowed VPS (isolated Compose project, Caddy internal TLS, migrations, register/login, CRUD, export, Secure cookie, backup/restore and full cleanup; [docs/deploy-local.md](docs/deploy-local.md)); permanent VPS/public DNS/TLS/Cloudflare Tunnel are out of scope.

**Local-first mode** — Android and the desktop shell start without a server. A local profile keeps the ledger in Room/SQLite, seeds a usable starter set, computes balances/reports/budget status with the server rules, and never needs a URL or account. The server becomes optional sync: connecting an empty server uploads the local outbox first; a server with data is never overwritten without an explicit destructive confirmation. See [`docs/local-first.md`](docs/local-first.md) and [ADR 0007](docs/decisions/0007-local-first-clients.md).

**`packages/py-core`** — the shared core: configuration, provider catalog and adapters, secret store, typed errors, MCP stdio kit, CLI kit, money, UUIDv7 and redacted JSON logging.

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
uv run fin report --month 2026-12
uv run fin mcp
```

Full check (py-core + API + CLI + web):

```bash
make check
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
cp .env.example .env            # fill DOMAIN, POSTGRES_PASSWORD, FIN_JWT_SECRET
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
- [`docs/learning/`](docs/learning/) — two Spanish notes on server-authoritative sync and integer money.

Architecture decisions live in [`docs/decisions/`](docs/decisions/).

## Architecture

    Android (Kotlin/Compose, Room, WorkManager) ─┐
    Tauri desktop (Rust, SQLite, sync engine) ───┼── HTTPS ── FastAPI ── PostgreSQL 16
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
      apps/fin-android/       Kotlin + Compose + Room client (offline Moves, sync)
      apps/fin-desktop/       Tauri 2 shell wrapping the fin-web build
      apps/fin-web/           React PWA: dashboard, accounts, transactions, reports, imports
      deploy/fin/             Docker Compose, Caddyfile, backup script
      packages/py-core/       Shared Python core (provider registry, MCP kit, CLI kit)
      docs/plans/             Complete product and platform plan
      docs/decisions/         Architecture decision records 0001-0006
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
    make install     # py-core venv + fin-api uv environment
    make web-install # fin-web dependencies
    make check       # py-core, fin-api and fin-web checks
    make build       # wheels/sdist for py-core and fin-api

The API tests run against PostgreSQL, not SQLite, because production uses JSONB and
partial unique indexes. `FIN_TEST_DATABASE_URL` overrides the default test database.

See [`CONTRIBUTING.md`](CONTRIBUTING.md) for the issue-first workflow and commit conventions.

## CI and releases

- Every push and pull request to `main` runs seven jobs: py-core (ruff, mypy, pytest, build), fin-api (ruff, mypy, pytest against PostgreSQL 16, build), fin-cli (ruff, mypy, pytest, build), fin-web (typecheck, Vitest, build), fin-android (assembleDebug, unit tests), fin-desktop (Tauri build with WebKitGTK) and workflow-lint.
- Releases are tag-driven (`v*`). The workflow builds the py-core wheel and sdist, the Ed25519-signed AppImage and the keystore-signed Android APK, merges `SHA256SUMS`, signs the merged file and publishes a GitHub release. Latest: `v0.1.3`.
- Branch protection blocks force pushes and deletion; it does not force pull requests for this personal repository.

## Security and privacy

- No API keys in the repository, configuration files, logs or tests.
- Passwords use Argon2id; refresh tokens are stored hashed, rotated and revoked on reuse.
- The web client keeps the access token in memory and the refresh token in an httpOnly cookie.
- AI provider keys are encrypted with AES-256-GCM under `FIN_MASTER_KEY`; they are never returned, logged or stored in clear text.
- Logs redact bearer tokens and common key/value secret shapes.
- The deployment keeps PostgreSQL unexposed, runs Caddy with TLS and security headers, and backs up nightly.
- Report a vulnerability through [GitHub private advisory](https://github.com/artur282/fin/security/advisories/new), never in a public issue.

## Limitations

- Phase 1: subscriptions, budgets, goals, reports, forecast, CSV/PDF import and the optional AI gateway work; PDF import requires a text-based table (scanned PDFs report OCR as unsupported), and the AI gateway has no key rotation command, embeddings or cost caps yet. Receipts are not built yet; Android and desktop now work with a local profile, and the server is optional sync.
- The 60-second demo is local and seeded; there is no hosted demo.
- Android: local mode (welcome, profile, seed, Room Home/Reports, connect/upload) and server mode (offline Moves, account/move detail, Room mirror, outbox and WorkManager) were verified on the lite_phone_37 emulator; the Room v1→v2 migration and persistence tests pass. The GitHub-release updater verifies the APK checksum and opens the installer; over-install needs the same signing key, and the install flow was not exercised on a device. Home/Reports read Room locally and the API in server mode; a physical device is the only remaining verification.
- Desktop: the Tauri 2 shell builds and wraps the web UI, auto-updates from GitHub releases (AppImage + `SHA256SUMS` + `SHA256SUMS.sig`, signature- and checksum-verified, AppImage-only), loads a configurable self-hosted origin and has a native SQLite mirror/outbox/sync/conflict foundation, a local profile, local balances/reports/budget status, a Tauri command layer, offline write commands, a sync bar, a conflict UI and an offline-first web data layer; the release is signed with a user-owned key, and running it needs the SDK WebKit helper path. Desktop server credentials are session-only in this slice.
- CI and the demo use the deterministic `mock` AI provider; real providers require a key and network.
- Local-first limits: one profile per install, no at-rest encryption for Room/SQLite, no FX conversion (reports use the base currency), and upload requires an empty server account. Desktop server credentials are session-only; a restart falls back to the device copy.
- The web app has PWA metadata but no service worker or offline cache.
- Multi-currency cashflow in the dashboard is limited to the user's base currency; there is no FX conversion yet.
- Registration is a bootstrap path in single-user mode; multi-user mode exists but email verification, password reset and rate limiting are not implemented.
- The Compose stack is an optional self-hosting path, validated with `docker compose config`, image builds, a local smoke test and a borrowed-VPS smoke test (Caddy internal TLS, migrations, auth/CRUD/export, backup/restore, full cleanup). Permanent VPS hosting, public DNS/TLS, Cloudflare Tunnel and a hosted demo are out of scope.
- The provider catalog is a starting point, not a live model registry.
- The Python core lives in `packages/py-core`; product code must never leak into it.

## License

MIT. See [`LICENSE`](LICENSE).
