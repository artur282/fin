# Fin roadmap

**Status:** Phase 1 is mostly implemented. The API, web client, CLI and MCP proxy cover auth,
accounts, categories, transactions, sync, subscriptions, budgets, goals, monthly reports,
cashflow forecast, CSV/PDF imports and an optional AI gateway. Android and the Tauri 2 desktop
shell also work with no server through a local profile; the server is optional sync. The Compose
stack is an optional self-hosting path, smoke-tested locally and on a borrowed test host;
permanent VPS deployment is out of scope. Scanned-PDF OCR is not built.

## Now

- [x] Repository contract: README, CI, templates, labels, branch protection, security policy.
- [x] Shared Python core: configuration, provider registry, OpenAI-compatible/Anthropic/Gemini adapters, mock provider, secret-store interface, typed errors, MCP stdio kit, CLI kit, money and UUIDv7.
- [x] Complete plan in `docs/plans/`.
- [x] Phase 1: FastAPI skeleton, auth, accounts, categories and transactions (M1).
- [x] Phase 1: server-authoritative sync change log, push/pull/bootstrap and the two-client proof (M2).
- [x] Phase 1: React dashboard, accounts and transaction views (M3, first slice).
- [x] Phase 1: Docker Compose stack with Caddy TLS, migrations and backups (M4, optional self-hosting, statically validated and locally/borrowed-host smoke-tested; permanent VPS deployment out of scope).
- [x] Phase 1: local Compose smoke test — Caddy internal TLS, migrations, register/login, CRUD, export, Secure cookie and backup/restore (issue #14).
- [x] Phase 1: borrowed-VPS smoke test — isolated Compose project, Caddy internal TLS, migrations, auth/CRUD/export, backup/restore and full cleanup (test-only; permanent VPS/public DNS/TLS/Cloudflare out of scope; issue #14).
- [x] Phase 1: subscriptions, budgets, goals, reports, cashflow forecast and CSV import (issue #19).
- [x] Phase 1: text-based PDF import through the same preview/commit pipeline (issue #23); scanned PDFs report OCR as unsupported in v1.
- [x] Phase 8: `fin` CLI (accounts, transactions, subscriptions, budgets, reports, forecast, imports, sync) and the MCP stdio proxy with guarded write tools (issue #18).
- [x] Phase 7: optional AI gateway with encrypted per-user keys, grounded ask with citations and deterministic-first categorization (issue #17).
- [x] Phase 1: reproducible 60-second local demo with real screenshots, measured evidence, six ADRs, two Spanish learning notes and a reviewer guide (issue #20; local only).
- [x] Phase 1: Señal design system applied to the web client (desktop sidebar, mobile bottom nav/drawer, self-hosted Archivo) with reusable tokens for desktop/Android (issue #25).
- [x] Phase 1: commit-order-safe sync change log with a per-user advisory lock and a two-connection test (issue #24).
- [x] Phase 1: full JSON export and password-confirmed account deletion from Settings (issue #26).
- [x] Phase 4 first slice: Android Compose with Señal, Room mirror, outbox, WorkManager sync, offline Moves, account/move detail, explicit conflicts, a v1→v2 Room migration and a GitHub-release APK updater (issue #16; physical-device verification and stable signing pending).
- [x] Phase 2 first slice: Tauri 2 desktop shell wrapping the fin-web build, GitHub-release auto-update (AppImage + SHA256SUMS), the AppImage release workflow, a configurable self-hosted web origin, the native SQLite mirror/outbox foundation, the sync engine with its conflict store, the Tauri command layer, optimistic offline writes, the sync bar, the conflict UI and the offline-first web data layer (issue #15; #27 closed except the environmental WebKit helper path).
- [x] Local-first Android and desktop: first-run local profile, seeded Room/SQLite ledger, local balances/reports/budget status, paged local reads, optional connect/upload to an empty server, conflict-safe upload and session fallback (issue #28).

## Next

- [x] Local backup and restore for Android and desktop local profiles: versioned JSON
  export, atomic destructive restore, portable projection, plaintext warning and a
  10 MiB cap (issue #42).
- [x] Phase 2: offline-first web data layer — mirrored reads and queued writes when the desktop is offline, online behavior unchanged (sync bar, conflict UI, auto-sync on reconnect).
- [ ] Phase 4: Android physical-device verification and release.

## Later

- [ ] Reports, forecast and CSV/PDF import hardening.
- [ ] Android account creation beyond the seeded `Cash` account.
- [ ] At-rest encryption for local Room/SQLite and persistent desktop server credentials.
- [ ] AI master-key rotation, embeddings, OCR and per-request cost caps.
- [ ] Receipt OCR.
- [ ] Signed desktop packages and an Android release.

## Out of scope for v1

- Bank connections, tax advice, teams, real-time collaboration and CRDT sync.
- A hosted multi-user service; the default is a self-hosted single user.
- Permanent VPS hosting, public DNS/TLS, Cloudflare Tunnel and a hosted demo.

The detailed milestones, risks and acceptance criteria are in [`docs/plans/02-fin.md`](docs/plans/02-fin.md) and [`docs/plans/04-roadmap.md`](docs/plans/04-roadmap.md).
