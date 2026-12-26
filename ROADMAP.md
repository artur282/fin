# Fin roadmap

**Status:** Phase 1 is implemented and tagged as `v0.7.0`. The API, web
client, CLI and MCP proxy cover auth with rate limiting and password/email recovery,
accounts, categories, transactions, server-authoritative sync, subscriptions, budgets,
goals, monthly reports, cashflow forecast and manual FX conversion, CSV/PDF imports with
scanned-PDF OCR, an optional AI gateway with cost caps, usage ledger, master-key rotation
and receipt OCR, plus local backup/encryption and import hardening. Android and the Tauri 2
desktop shell work with no server through a local profile (account CRUD on Android, FX
mirrors/conversion, encrypted backup option, SQLCipher-encrypted local databases and
keyring-backed desktop credentials); the server is optional sync. The web PWA ships an
app-shell service worker (offline data in a browser still requires the desktop native
local mode). The Compose stack is an optional
self-hosting path, smoke-tested locally and on a borrowed test host; permanent VPS
deployment is out of scope. Remaining limits are listed in [Next](#next) and
[Later](#later) and in the root README.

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
- [x] Phase 1: text-based PDF import through the same preview/commit pipeline (issue #23); scanned-PDF OCR fallback added in issue #50.
- [x] Phase 8: `fin` CLI (accounts, transactions, subscriptions, budgets, reports, forecast, imports, sync) and the MCP stdio proxy with guarded write tools (issue #18).
- [x] Phase 7: optional AI gateway with encrypted per-user keys, grounded ask with citations and deterministic-first categorization (issue #17).
- [x] Phase 1: reproducible 60-second local demo with real screenshots, measured evidence, six ADRs, two Spanish learning notes and a reviewer guide (issue #20; local only).
- [x] Phase 1: Señal design system applied to the web client (desktop sidebar, mobile bottom nav/drawer, self-hosted Archivo) with reusable tokens for desktop/Android (issue #25).
- [x] Phase 1: commit-order-safe sync change log with a per-user advisory lock and a two-connection test (issue #24).
- [x] Phase 1: full JSON export and password-confirmed account deletion from Settings (issue #26).
- [x] Phase 4 first slice: Android Compose with Señal, Room mirror, outbox, WorkManager sync, offline Moves, account/move detail, explicit conflicts, a v1→v2 Room migration and a GitHub-release APK updater (issue #16; physical-device verification and signed release remain in Next).
- [x] Phase 2 first slice: Tauri 2 desktop shell wrapping the fin-web build, GitHub-release auto-update (AppImage + SHA256SUMS), the AppImage release workflow, a configurable self-hosted web origin, the native SQLite mirror/outbox foundation, the sync engine with its conflict store, the Tauri command layer, optimistic offline writes, the sync bar, the conflict UI and the offline-first web data layer (issue #15; #27 closed except the environmental WebKit helper path).
- [x] Local-first Android and desktop: first-run local profile, seeded Room/SQLite ledger, local balances/reports/budget status, optional connect/upload to an empty server, conflict-safe upload and session fallback (issue #28).
- [x] Local backup and restore for Android and desktop local profiles: versioned JSON export, atomic destructive restore, portable projection, plaintext warning and a 10 MiB cap (issue #42); optional encrypted v2 envelope added in issue #46.
- [x] Phase 2: offline-first web data layer — mirrored reads and queued writes when the desktop is offline, online behavior unchanged (sync bar, conflict UI, auto-sync on reconnect).
- [x] Dependency automation: Dependabot for pip/npm/cargo/docker/GitHub Actions/Gradle (desktop npm and Android Gradle), SHA-pinned workflow actions, `pip-audit` 2.10.1 for py-core/API/CLI, npm audit for web/desktop and Rust audit checks, plus dependency policy tests over manifests and tracked lock files (issue #29).
- [x] Multi-currency FX: manual per-user `fx_rates` entity with migration, `/v1/fx-rates` CRUD, sync/bootstrap/export, integer-micros as-of direct/reciprocal conversion (round half away from zero), additive converted/excluded/applied-rate metadata in reports/budgets/forecast with missing-rate exclusion and legacy note, CLI `fin fx`, web Settings/Reports/Forecast updates and Android/desktop/web local parity (issue #45; ADR 0009).
- [x] Encrypted local backup v2 envelope (AES-256-GCM, PBKDF2-HMAC-SHA256 600000 iterations, shared Android/desktop vector, v1 compatibility, typed passphrase errors) and desktop OS-keyring server credentials with memory-only fallback when unavailable (issue #46; ADR 0008 and ADR 0007 amendments).
- [x] Android accounts CRUD beyond the seeded `Cash` account: All/Active/Archived filters, create/edit/archive/unarchive, outbox coalescing and currency-change validation (issue #47).
- [x] PWA app-shell service worker: production-gated versioned registration, network-first navigation fallback, cache-first static assets, `/v1`/`/health`/non-GET/cross-origin bypass and nginx `/sw.js` no-cache; browser offline data/auth unchanged (issue #48).
- [x] AI cost controls and key rotation: integer-micros pricing with env overrides, additive `estimated_cost_micros`, per-request/daily caps with typed `cost_cap_exceeded`, `ai_usage` ledger, CLI cost display/exit mapping and transactional `fin-api rotate-master-key` (issue #49; ADR 0005 amendment).
- [x] Receipt OCR and scanned-PDF fallback: `POST /v1/ai/ocr` with strict 5 MiB image/magic-byte/EXIF-strip handling, vision provider gating, structured receipt output, usage kind `ocr`, web `/receipts` confirmation flow, CLI `fin ocr` and bounded scanned-PDF OCR through imports (issue #50; ADR 0005 amendment).
- [x] AI insights suite: learned categorization rules from manual corrections with bulk preview/apply (issue #63), receipt OCR category suggestion and duplicate transactions (issue #64), import mapping inference with opt-in counterparty normalization (issue #65), bounded read-only tools for grounded ask (issue #66), deterministic anomaly detection with optional AI explanation (issue #67), and monthly narrative summaries plus budget suggestions (issue #68).
- [x] Auth hardening: in-memory single-process auth rate limiting, pluggable Console/SMTP mailer, single-use SHA-256 reset/verify tokens, forgot/reset/verify/resend endpoints, opt-in email verification default false, `DELETE /v1/me` cookie clearing and web recovery pages (issue #51).
- [x] Hardening and backups: strict CSV parsing and field limits, typed PDF errors/caps, import commit locking and replay accounting, 10 MiB schema content limits, int64 money bounds, archived-account create payloads, UTC date defaults, budget category cache, desktop backup snapshot/validation parity, Android restore ordering/UTF-8/cap and web centralized file-size/revoke/download notices (issue #52).
- [x] Local database encryption at rest: desktop SQLite and Android Room ledgers always open with SQLCipher (`bundled-sqlcipher` on desktop with `FIN_DESKTOP_DB_KEY`/keyring/0600 key-file custody; `sqlcipher-android` 4.21.0 on Android with a Keystore-wrapped passphrase), in-place plaintext migration (`ATTACH`/`sqlcipher_export` with keyed integrity checks and atomic replacement), typed failures, no plaintext fallback and separate v2 backups (issue #53 closed; ADR 0010). Server PostgreSQL volumes/dumps remain unencrypted at rest.
- [x] Second audit fixes (issue #71): release Android builds require an explicit HTTPS URL instead of prefilling the cleartext emulator address (debug keeps http://10.0.2.2:8000); goals reject a currency different from the linked account and past target dates, and the web caps the displayed fraction while showing the linked balance; deleting an account with live transactions is rejected with an archive hint; transaction sign must match the category kind and unknown account/category return 404; subscription detection skips essential categories (housing, groceries, transport, utilities, bills, health, insurance); anomalies and Ask context summaries pluralize correctly; budget suggestions only match an existing budget with the same category, currency and month; the refresh rate-limit bucket has its own configurable budget (120/min default); web Reports/Forecast show an inline error for invalid currencies instead of falling back, the dashboard FX note is accurate, and the goal form rejects past dates.
- [x] Android feature parity (issue #81): a More tab in server mode exposes Budgets (status, create/edit/delete, suggestions), Goals / savings plans (capped progress display, linked-account balance, past-date validation), Subscriptions (Detect, Confirm/Ignore/Delete), Forecast (3/6/12 months, currency validation, renewals), AI Ask (citations, usage, context), AI providers (status, add/test/remove), Receipts OCR (image picker, suggested category, duplicates, Create transaction) and Imports (CSV picker, mapping inference, preview, commit); server-mode Reports adds the AI monthly summary and anomalies cards with AI explanation. Local mode explains these server features and never calls the API; view-model tests cover every screen.
- [x] Financial framework and AI document ingestion (issue #82): currency codes widened to 3-10 uppercase alphanumeric (USDC/USDT/BTC) across API, web and Android with a migration; linked two-account transfers; planned events with recurrence, scenarios, projection and plan-vs-real; weekly budgets, category needs/wants/savings buckets and 50/30/20 allocation with available pocket; goal priority, required monthly, buffer and milestones; runway; reminders; investments; FX source labels; AI framework parse/preview/apply from .md/.txt with deterministic fallback; web Plan/Framework pages and Android Plan/Framework screens.
- [x] Financial framework UI follow-ups (issue #83): web FX rate source labels, goal milestones and priority UI, transfer form in TransactionsPage; Android Plan screen management (allocation settings, plan vs real, planned events, reminders, investments) and Framework apply section toggles.
- [x] Update notices (issue #84): web shell compares the embedded app version with GitHub's latest release (semver, 30-minute sessionStorage throttle, silent failures) and shows a dismissible banner with release notes and Reload; the desktop updater exposes `update_ready_version` and the bundled web shell polls it to show a restart notice; tests cover verifier helpers, throttle and banner states.
- [x] Windows desktop installer and auto-update (issue #85): Tauri NSIS per-user installer (`Fin_<version>_x64-setup.exe`, non-portable, allows no downgrades), built and published by the release workflow and covered by the signed merged `SHA256SUMS`; the desktop updater handles Windows by downloading the verified `*-setup.exe`, launching it with `/P /UPDATE /R` and exiting, with Rust unit tests for installer asset matching, update flags and local-build skipping.
- [x] Online FX lookup (issue #94): explicit **Fetch online rate** / **Update online rates** in the shared FX rates card via the keyless `open.er-api.com` endpoint (base currency code only, UTC rate date, integer micros), saving ordinary per-user rates with source `open.er-api.com`; desktop local mirror schema v5 adds `fx_rates.source` across writes, sync projections, backups and offline reads; docs/ADR 0009 updated.
- [x] Desktop local AI and Ask-first UX (issue #95): AI settings and onboarding configure providers/API keys in a device profile (OpenCode default model, enabled API key field, metadata in localStorage, keys only in the OS keyring), local `/v1/ai/status|providers|ask` served by the offline layer, Rust provider bridge for OpenAI-compatible/Anthropic/Gemini/mock with safe errors and a probe command, local Ask context/citations/validated `create_transaction` drafts/images/history, Ask as the default `/` view with Dashboard at `/dashboard`, and local mode never prompting to connect to a server (sync bar/conflicts hidden, neutral copy).
- [x] Android full audit fixes (issue #70): plaintext→SQLCipher migration opens the legacy database with `CREATE_IF_NECESSARY` and attaches/detaches with bound parameters so the passphrase no longer leaks to logcat (instrumented migration tests now run green on the API 37 emulator); session-scoped `ViewModelStoreOwner` per mode plus WelcomeViewModel reset on success; detail back stack keeps account filters; Moves/detail/Accounts/FX sync labels adapt to local mode, Moves writes trigger sync, delete copy matches unsynced creates, conflict dialog auto-closes; `ACCESS_LOCAL_NETWORK` runtime request for Android 16/17 private-network URLs, debug-only cleartext; server base currency stored on login/connect and Settings updates after a base-currency change; Reports month navigation; FX edit; backup passphrase clearing; pluralization fixes; formatted amount previews; 720dp max-width on wide screens.

## Next

- [ ] Android physical-device verification and signed release (issue #16); the SQLCipher plaintext→encrypted migration instrumented tests are green on the API 37 emulator (#70), physical-device verification of the signed release remains.
- [ ] Signed desktop packages: the Windows NSIS installer is built but not Authenticode-signed (SmartScreen warning), and a signed `.deb` package is not built (the AppImage release is signed).

## Later

- [ ] Embeddings and semantic retrieval for the optional AI assistant (not in v1).
- [ ] Automatic/background FX rate ingestion or historical provider beyond the explicit `open.er-api.com` lookup shipped in #94 (manual rates and missing-rate exclusion remain the conversion baseline).
- [ ] Encrypted server PostgreSQL volumes/dumps (local Android and desktop ledgers use SQLCipher; server storage still relies on host and backup-storage protection).

## Out of scope for v1

- Bank connections, tax advice, teams, real-time collaboration and CRDT sync.
- A hosted multi-user service; the default is a self-hosted single user.
- Permanent VPS hosting, public DNS/TLS, Cloudflare Tunnel and a hosted demo.

The detailed milestones, risks and acceptance criteria are in [`docs/plans/02-fin.md`](docs/plans/02-fin.md) and [`docs/plans/04-roadmap.md`](docs/plans/04-roadmap.md).
