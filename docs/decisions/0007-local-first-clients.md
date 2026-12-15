# ADR 0007 — local-first clients with an optional server

**Date:** 2026-12-14
**Status:** accepted

## Context

Fin was designed server-first: the API owns the canonical ledger, and the desktop and
Android clients keep mirrors, outboxes and sync engines but still require a server to
sign in and to bootstrap. A user who installs the APK or the AppImage cannot use the
product without a VPS, which contradicts the "on every device" promise and the
single-user, self-hosted default.

Android cannot run the current API stack (FastAPI, PostgreSQL, Alembic) on the device.
Bundling a server on desktop would create a second backend and still leave Android
dependent on it. Both clients already have the pieces a local-first product needs: Room
and SQLite mirrors of the six entities, an outbox with coalescing, sync cursors and
conflict handling.

## Decision

- **Local profile is a first-class mode.** On first run the client offers
  *Use on this device* and *Connect to a server*. A local profile has a stable profile id
  and a base currency, no tokens and no network requirement.
- **The local store is the source of truth in local mode.** Reads and writes go to
  Room/SQLite. Writes still apply optimistically and enqueue one coalesced outbox
  mutation, so the outbox is the upload record if a server is connected later.
- **Local reports mirror the server rules.** Balances, the monthly report and budget
  status are computed from local rows with the same formulas, currency filter and
  excluded-transaction count as `services/reports.py` and `services/budgets.py`. There
  is no FX conversion, matching the v1 server rule.
- **The server is optional sync.** Connecting a local profile to an empty server account
  pushes the outbox first, applies the results, then bootstraps and pulls. A server that
  already has financial data is never overwritten by an upload: the client offers an
  explicit destructive *Use server data* path or cancels.
- **The desktop native bridge is the default data source in local mode**, online or
  offline. The browser build and the desktop server profile keep the existing HTTP
  behavior. Server-only surfaces (forecast, imports, AI, export, devices, detection)
  return a typed "connect a server" message.
- **Local mode is single-profile per install** and single-user, consistent with the
  product default. Multi-profile support is out of scope.

## Consequences

- A local profile works in airplane mode after the first paint: the welcome, the seed,
  Home, Moves, reports and settings never block on the network.
- The local outbox can wait indefinitely for a server; its unique `(entity, entity_id)`
  row and coalescing keep it bounded by the number of entities, not by the number of
  edits.
- The first local use seeds a `Cash` account and seven categories so the app is usable
  immediately. The seed is idempotent and is not applied to a non-empty ledger.
- Local databases are not encrypted at rest in this slice. Room and SQLite hold finance
  data on the device; at-rest encryption is a follow-up.
- Desktop server credentials are session-only in this slice. A restart without a server
  session returns to the local profile; persistent credentials need a keyring-backed
  store, not a plaintext SQLite row.
- Uploading a populated local ledger into a populated server account is out of scope.
  The safe contract is upload to an empty account, or explicitly replace the local data
  with the server data.
- The upload order matters: `push` before `bootstrap`. A bootstrap first would replace
  the local rows with the empty server snapshot and lose the outbox's target rows.
- The Playwright/browser tests and the server-profile desktop path stay on the existing
  HTTP contract, so the web app remains a normal client of the API.

## Amendment: local backup and restore (2026-12-14)

ADR 0008 adds a local-only versioned JSON backup and restore path. A local profile
exports `fin-backup-YYYY-MM-DD.json` and can atomically replace its ledger from it
without a server. The file is plaintext and capped at 10 MiB; restore clears and
re-enqueues sync state. Server profiles keep the server export. See ADR 0008.

## Amendment (2026-12-14): FX, encrypted backups, keyring credentials, Android accounts and PWA shell scope

These changes extend the local-first clients while preserving the profile and sync
rules above:

- **FX conversion mirrors the server.** Android Room schema v3 and desktop SQLite schema
  v4 add `fx_rates` to the synced entities and outbox. Local reports and budgets convert
  foreign rows with the latest rate on or before each transaction date (direct then
  reciprocal, integer micros, half away from zero), matching the API; the web local
  ledger uses BigInt parity. The web Settings FX card, report currency selector and
  conversion metadata apply in the native local mode and server mode. Forecast stays
  server-only in local mode. This supersedes the earlier consequence that local reports
  had no FX conversion; see ADR 0009.
- **Encrypted backups and fx_rates in backups.** The backup envelope gains an optional
  passphrase v2 format shared with Android (ADR 0008 amendment). Plaintext v1 stays the
  default without a passphrase. Backups include optional `fx_rates`; older backups
  without that key restore with no rates. Restored archived accounts upload as archived
  and categories are re-enqueued parent-first.
- **Desktop server credentials persist in the OS keyring.** The refresh token, normalized
  server base URL and account email are stored under the `fin-desktop` keyring service;
  the access token stays in memory only and is restored/rotated through the keyring.
  Sign-out and 401 responses clear the keyring entry. When the keyring is unavailable the
  command returns a typed error; login still succeeds as a memory-only session with an
  explicit notice, and credentials are never written to plaintext files or SQLite. This
  supersedes the earlier consequence that desktop credentials were session-only.
- **Android accounts CRUD.** Android can list accounts with All/Active/Archived filters
  and create, edit, archive and unarchive accounts beyond the seeded `Cash` account,
  with API validation, outbox coalescing and currency-change rejection while live
  transactions exist. This supersedes the earlier seeded-account-only limitation.
- **PWA offline scope is the app shell only.** `public/sw.js` caches the app shell
  (network-first navigation falling back to `/index.html`, cache-first static assets,
  versioned cache, bypass for `/v1`, `/health`, non-GET, cross-origin and `/sw.js`)
  and registration is production-gated. The browser data layer and auth flow are
  unchanged: browser offline data still requires the desktop native local mode; the
  service worker does not make financial data available offline in a browser.
- **Remaining limits.** Room/SQLite databases are still not encrypted at rest
  (follow-up issue #53); local mode remains single-profile and upload still requires an
  empty server account. Desktop server profiles with no restored keyring session fall
  back to the device copy with a notice.

## Amendment (2026-12-15): database encryption at rest

Local databases are no longer plaintext: the desktop native SQLite ledger and the Android
Room ledger are always opened with SQLCipher, with key custody, in-place plaintext
migration, typed failures, no plaintext fallback and key-loss recovery documented in
[ADR 0010](0010-database-encryption-at-rest.md). This supersedes the earlier consequences
that local databases were not encrypted at rest and removes database encryption from the
remaining limits; local mode stays single-profile, upload still requires an empty server
account, and Android physical-device execution of the instrumented migration test remains
pending. Server PostgreSQL volumes/dumps remain unencrypted at rest.

## Alternatives considered

- **Embed the API in the clients:** impossible on Android with the PostgreSQL-backed
  stack; a second SQLite backend on desktop would split the data model and the tests.
- **Require a VPS:** rejected by the product requirement; it is exactly the failure the
  user reported.
- **Read-only offline demo:** shows screens but cannot create or edit data, so it is not
  a usable app.
- **CRDT merge for upload:** finance needs auditable, explicit resolution; the existing
  server-authoritative sync and conflict UI already define the contract.

Related: [ADR 0006](0006-server-authoritative-sync.md), [ADR 0002](0002-mutation-service.md),
[`odd/tasks/local-first-clients.md`](../../odd/tasks/local-first-clients.md).