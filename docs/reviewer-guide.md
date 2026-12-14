# Reviewer guide

Fin is a self-hosted personal-finance system: FastAPI + PostgreSQL, a React PWA,
a Typer CLI and an MCP proxy. This guide lets you review the project in about ten
minutes without reading every file.

## 1. Read the claims (3 minutes)

1. [`README.md`](../README.md) — what works, how to run it and the honest limits.
2. [`docs/demo.md`](demo.md) — the 60-second tour and the seeded numbers.
3. [`docs/evidence.md`](evidence.md) — every published number and its source.
4. The ADRs in [`docs/decisions/`](decisions/): repository split (0001), mutation
   service (0002), single-currency reports (0003), CSV imports (0004), AI gateway
   (0005) and server-authoritative sync (0006).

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
| Android | `apps/fin-android/app/src/main/java/com/artur282/fin`, `app/src/androidTest/.../MigrationTest.kt` | Room mirror, outbox, WorkManager sync, account/move detail, explicit conflicts, local backup/restore, a v1→v2 migration with instrumented tests and a GitHub-release APK updater; Home/Reports online; emulator runtime verified, physical device/install flow pending |
| Desktop | `apps/fin-desktop`, `src-tauri/src/{updater,web_url}.rs`, `src-tauri/src/local/` | Tauri 2 shell + GitHub-release updater + configurable self-hosted web origin + native SQLite mirror, outbox, sync engine, conflict store, Tauri command layer, optimistic offline writes, sync bar, conflict UI and offline-first web data layer |
| Imports | `apps/fin-api/src/fin_api/services/csv_import.py`, `pdf_import.py`, `routes/imports.py` | Preview/commit share rules, duplicate detection, idempotent re-commit |
| AI | `apps/fin-api/src/fin_api/crypto.py`, `services/ai_gateway.py` | AES-256-GCM, AAD `user_id\|provider`, keys never returned or logged, citations validated |
| Web auth | `apps/fin-web/src/lib/api.ts`, `auth.tsx` | Access token in memory only, refresh in an httpOnly cookie, single-flight refresh |

The API is self-documenting at <http://127.0.0.1:8000/docs>. The OpenAPI schema
has 42 paths at the recorded commit.

## 4. Check the evidence (1 minute)

- `make check` must be green: 64 py-core + 193 API + 80 CLI + 198 web tests;
  `make android-check` adds 131 JVM tests; the emulator run adds 2 instrumented Room migration/persistence tests. The desktop crate runs 89 lib + 63 bin tests from `apps/fin-desktop/src-tauri`.
- CI run [48927130196](https://github.com/artur282/fin/actions/runs/48927130196)
  is the last recorded full run (6/6 jobs).
- The screenshots in [`docs/screenshots/`](screenshots/) are real seeded data,
  captured at 1280x900 with Playwright.

## What to challenge

- **Single-currency reports.** FX is deliberately out of scope (ADR 0003); the
  report counts excluded transactions and says so. Challenge the UX, not the math.
- **AI providers.** Only the deterministic `mock` provider is exercised in CI and
  the demo; real providers need a key and network. The gateway strips provider
  error bodies and never returns a key.
- **Deployment.** The Compose stack is smoke-tested locally and on a borrowed
  VPS end to end (`docker compose config`, image builds, in-image migrations, Caddy
  internal TLS, register/login, CRUD, export, Secure cookie, backup/restore and
  full cleanup), but has no permanent host or public DNS/TLS/Cloudflare Tunnel.
  The Cloudflare account has no zones/tunnels. Do not read the deploy docs as an
  uptime claim; see `docs/deploy-local.md`.
- **Desktop and Android.** Both work with no server through a local profile. Desktop is a Tauri 2 shell wrapping the web build with auto-update from GitHub releases (AppImage + SHA256SUMS + Ed25519 signature; the network E2E test covers download and verification). It builds against the Flatpak GNOME SDK WebKitGTK and has a native SQLite mirror, a profile/seed, local balances/reports/budget status, paged reads, outbox, sync engine and conflict store, local backup/restore, a Tauri command layer, optimistic offline writes, a sync bar, a conflict UI, an offline-first web data layer and connect/upload to an empty server; running it still needs the SDK WebKit helper path, which this host lacks. Android is local-first: a token-free profile, seed, Room Home/Reports, connect/upload, plus Room, outbox, WorkManager, offline Moves, account/move detail, conflicts, local backup/restore, a v1→v2 migration and a GitHub-release APK updater with 131 JVM + 2 instrumented tests; the installer requires the same signing key and unknown-sources permission, and a physical device is the only remaining verification.
- **Change-log commit order.** ADR 0006 documents the per-user advisory lock that makes `seq` order equal commit order; `tests/test_sync_order.py` proves a second mutation blocks until the first commits.
- **PDF import.** Text-based PDFs only; scanned PDFs return a typed error because
  v1 has no OCR.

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
packages/py-core/  shared config, providers, money, MCP kit, CLI kit
deploy/fin/        Docker Compose, Caddy, backups
docs/plans/        the product plan and milestones
docs/decisions/    ADRs 0001-0006
docs/learning/     two Spanish learning notes
```

If something does not match, open an issue with the command, the observed output
and the commit; do not rely on the screenshots alone.
