# Reviewer guide

Fin is a self-hosted personal-finance system: FastAPI + PostgreSQL, a React PWA,
a Typer CLI and an MCP proxy. This guide lets you review the project in about ten
minutes without reading every file.

## 1. Read the claims (3 minutes)

1. [`README.md`](../README.md) — what works, how to run it and the honest limits.
2. [`docs/demo.md`](demo.md) — the 60-second tour and the seeded numbers.
3. [`docs/evidence.md`](evidence.md) — every published number and its source.
4. The ADRs in [`docs/decisions/`](decisions/): repository split (0001), mutation
   service (0002), single-currency reports (0003, amended by 0009), CSV imports
   (0004), AI gateway (0005, amended for cost caps/rotation/OCR), server-authoritative
   sync (0006), local-first clients (0007), local backup and restore (0008),
   multi-currency FX (0009) and database encryption at rest (0010).

## 2. Run it (2 minutes)

```bash
make install && make web-install
make check          # py-core + API + CLI + web, PostgreSQL required
make android-check  # Android assemble + JVM tests (JDK 21 + SDK 37)
make demo-reset     # seeded demo at http://127.0.0.1:5173
```

Sign in with `demo@example.com` / `demo-password-123`. Follow the tour in
[`docs/demo.md`](demo.md); press Ctrl+C to stop. If you prefer not to run it now,
[`docs/demo.webm`](demo.webm) is a recorded 58.92-second run.

## 3. Inspect the risky parts (4 minutes)

| Area | Where to look | What to verify |
|---|---|---|
| Money | `packages/py-core/src/py_core/money.py`, `apps/fin-api/src/fin_api/models.py` | Integer minor units, ISO-4217, no floats, `amount_minor <> 0` |
| Sync | `apps/fin-api/src/fin_api/routes/sync.py`, `mutations.py`, `tests/test_sync.py` | `mutation_id` idempotency, `base_version` conflicts, monotonic `seq`, two-client proof |
| Writes | `apps/fin-api/src/fin_api/mutations.py` | One write path for REST and sync; one change row per mutation; a per-user advisory lock makes seq order equal commit order |
| Data ownership | `apps/fin-api/src/fin_api/routes/data.py`, `apps/fin-web/src/pages/SettingsPage.tsx` | Export excludes tokens and secrets; delete needs the password plus DELETE and cascades |
| Android | `apps/fin-android/app/src/main/java/com/artur282/fin`, `app/src/androidTest/.../{MigrationTest,DatabaseEncryptionMigrationTest}.kt` | Room mirror including `fx_rates` (schema v3), SQLCipher-encrypted `fin.db` with a Keystore-wrapped passphrase and plaintext migration, account CRUD, outbox, WorkManager sync, account/move detail, explicit conflicts, local backup/restore with optional v2 encryption, migrations with instrumented tests (the SQLCipher migration test compiles but has not run on a device/emulator) and a GitHub-release APK updater; physical device/install flow pending |
| Desktop | `apps/fin-desktop`, `src-tauri/src/{updater,web_url}.rs`, `src-tauri/src/local/` | Tauri 2 shell + GitHub-release updater + configurable self-hosted web origin + SQLCipher-encrypted native SQLite mirror (schema v4; env/keyring/0600 key-file custody and in-place plaintext migration), FX mirror, keyring credentials, encrypted backup option, outbox, sync engine, conflict store, Tauri command layer, optimistic offline writes, sync bar, conflict UI and offline-first web data layer |
| Imports | `apps/fin-api/src/fin_api/services/csv_import.py`, `pdf_import.py`, `routes/imports.py` | Preview/commit share rules, duplicate detection, idempotent re-commit, bounded scanned-PDF OCR fallback when a vision provider is configured |
| AI | `apps/fin-api/src/fin_api/crypto.py`, `services/ai_gateway.py`, `services/ai_usage.py`, `services/ocr.py` | AES-256-GCM, AAD `user_id\|provider`, keys never returned or logged, citations validated, cost caps and usage ledger, OCR image stripping/no storage, master-key rotation |
| Web auth | `apps/fin-web/src/lib/api.ts`, `auth.tsx`, `pages/ForgotPasswordPage.tsx`, `pages/ResetPasswordPage.tsx`, `pages/VerifyEmailPage.tsx` | Access token in memory only, refresh in an httpOnly cookie, single-flight refresh, recovery/verification pages |

The API is self-documenting at <http://127.0.0.1:8000/docs>; the OpenAPI path list
is generated from the running app.

## 4. Check the evidence (1 minute)

- `make check` (py-core, API, CLI and web) and `make android-check` (Android
  assemble + JVM tests) must be green; the desktop crate runs `cargo test` from
  `apps/fin-desktop/src-tauri`. Current counts are not duplicated in this guide; run
  the commands for the authoritative result. `docs/evidence.md` records the last
  measured run and predates the latest slices.
- The current CI workflow has seven jobs (py-core, API, CLI, web, Android, desktop
  and workflow-lint); see `.github/workflows/ci.yml`.
- The screenshots in [`docs/screenshots/`](screenshots/) are real seeded data,
  captured at 1280x900 with Playwright.

## What to challenge

- **FX conversion.** Rates are manual per-user rows in integer micros with as-of
  direct/reciprocal lookup (ADR 0009, amending ADR 0003). A missing rate excludes the
  row and preserves the legacy single-currency note. Challenge the UX and rate entry,
  not the integer arithmetic.
- **AI providers and costs.** Only the deterministic `mock` provider is exercised in
  CI and the demo; real providers need a key and network. Cost caps reject over-cap
  calls before provider access, usage is estimated from the local pricing catalog,
  and the gateway strips provider error bodies and never returns a key.
- **Deployment.** The Compose stack is smoke-tested locally and on a borrowed
  VPS end to end (`docker compose config`, image builds, in-image migrations, Caddy
  internal TLS, register/login, CRUD, export, Secure cookie, backup/restore and
  full cleanup), but has no permanent host or public DNS/TLS/Cloudflare Tunnel.
  The Cloudflare account has no zones/tunnels. Do not read the deploy docs as an
  uptime claim; see `docs/deploy-local.md`.
- **Desktop and Android.** Both work with no server through a local profile. Desktop is a Tauri 2 shell wrapping the web build with auto-update from GitHub releases (Linux AppImage in place, Windows NSIS installer verified and launched with `/P /UPDATE /R`; SHA256SUMS + Ed25519 signature; the network E2E test covers download and verification). It builds against the Flatpak GNOME SDK WebKitGTK on Linux and with `npm run build:win` on Windows and has a native SQLite mirror, a profile/seed, local balances/reports/budget status, paged reads, outbox, sync engine and conflict store, local backup/restore, a Tauri command layer, optimistic offline writes, a sync bar, a conflict UI, an offline-first web data layer and connect/upload to an empty server; running it still needs the SDK WebKit helper path, which this host lacks. Android is local-first: a token-free profile, seed, Room Home/Reports, connect/upload, plus Room, outbox, WorkManager, offline Moves, account/move detail, conflicts, local backup/restore, SQLCipher encryption with a Keystore-wrapped key, a v1→v2 migration and a GitHub-release APK updater; JVM tests and compiled instrumented migration tests cover the client (the SQLCipher plaintext→encrypted migration test has not run on a device/emulator), the installer requires the same signing key and unknown-sources permission, and a physical device is the remaining verification.
- **Database encryption.** ADR 0010 covers SQLCipher on Android and desktop, desktop key custody (`FIN_DESKTOP_DB_KEY` → OS keyring → `<db>.key` 0600 fallback), in-place plaintext migration and key-loss recovery. Challenge the weaker key-file fallback, the lack of a user passphrase/biometric gate on Android and the fact that the Android plaintext→encrypted migration instrumented test has not run on a device or emulator; server PostgreSQL volumes/dumps remain unencrypted at rest.
- **Change-log commit order.** ADR 0006 documents the per-user advisory lock that makes `seq` order equal commit order; `tests/test_sync_order.py` proves a second mutation blocks until the first commits.
- **PDF import and OCR.** Text-based PDF tables parse directly. Scanned PDFs without
  a text table use the bounded vision OCR fallback (at most 10 rendered pages; PDF
  caps 50 pages, 1000 rows, 10,000 cells) when a vision-capable provider is
  configured; otherwise they return a typed error. Receipt OCR uses the same vision
  path and never stores images.

## Reviewer checklist

- [ ] `make check` is green on a clean clone with PostgreSQL available.
- [ ] `make demo-reset` reaches the seeded dashboard in seconds.
- [ ] The dashboard and report numbers match [`docs/evidence.md`](evidence.md).
- [ ] Replaying a sync mutation returns the previous result instead of applying twice.
- [ ] A stale `base_version` produces a conflict with the server version and payload.
- [ ] A provider key never appears in a response, a log line or the database in clear text.
- [ ] The limitations in the README are specific enough to be falsifiable.

## File map

```text
apps/fin-api/      FastAPI, SQLAlchemy, Alembic, sync, reports, imports, AI gateway
apps/fin-cli/      fin CLI and MCP stdio proxy
apps/fin-desktop/  Tauri 2 shell around the web build
apps/fin-web/      React 19 + Vite client
packages/py-core/  shared config, providers, pricing, money, MCP kit, CLI kit
deploy/fin/        Docker Compose, Caddy, backups
docs/plans/        the product plan and milestones
docs/decisions/    ADRs 0001-0010
docs/learning/     two Spanish learning notes
```

If something does not match, open an issue with the command, the observed output
and the commit; do not rely on the screenshots alone.
