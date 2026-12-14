# fin-desktop-offline

Objective: first offline slice for #27 — a native SQLite store and outbox foundation inside the Tauri shell. No UI or network wiring yet.

## Specs

S1. Local schema. A versioned SQLite database mirrors accounts, categories, transactions, subscriptions, budgets and goals, plus outbox_mutations and sync_state. IDs are text UUIDs, money is integer minor units, dates are ISO strings, versions are integers, soft deletes use deleted_at. Foreign keys and indexes for the sync queries. WAL mode.

S2. Outbox. Enqueue create/update/delete mutations with a stable UUID mutation_id, base_version and JSON payload. At most one pending mutation per entity and entity_id: a later edit coalesces into the existing pending mutation, keeping its mutation_id, while deletes replace creates/updates. Pending count and list queries for the UI.

S3. Apply remote changes. Apply a change payload by entity and version inside a transaction: create when absent, update when the incoming version is newer, delete on op=delete, store tombstones, and advance sync_state.last_seq only after the batch. Idempotent replay of the same change.

S4. Quality. Unit tests with a temporary database cover schema, outbox coalescing, pending counts, create/update/delete apply, stale/duplicate versions, tombstones and last_seq. cargo fmt, clippy -D warnings, cargo test, cargo build with the Flatpak GNOME SDK sysroot.

## Assumptions

A1. The web UI still uses the remote API; this slice is the native data foundation.
A2. Auth tokens stay outside SQLite.
A3. Conflict UI and the sync worker are the next slice.
A4. No new system packages.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S4 | delegated | in progress | apps/fin-desktop/src-tauri/src/local |

## Log

L1 (user, verbatim): "QUITA EL Deploy permanente DEL PLAN y continua con el desarrollo de lo que falta"

L2: Plan scope updated (permanent VPS out of scope, 0494ee8). Desktop API wiring via FIN_DESKTOP_WEB_URL committed 5f23634. Starting the native offline foundation before the conflict UI.

### Slice 2 — sync engine, conflicts and HTTP client

S5. Sync engine. `LocalStore` plus a `SyncApi` trait (bootstrap/push/pull) run one sync: bootstrap only when the mirror has never bootstrapped and the outbox is empty; then push pending mutations in batches of 100 until none remain; then pull pages of 200 from the stored cursor until `has_more` is false or the cursor stops advancing. The cursor moves only through `apply_batch`. Any failure leaves the outbox and cursor untouched. A server that answers with no applied and no conflicts ends the push loop; `next_seq <= since` ends the pull loop. The engine never logs tokens or payload bodies.

S6. Conflict storage. Migration 2 adds `conflicts` (mutation_id, entity, entity_id, op, base_version, server_version, server_payload JSON, reason, created_at, resolved_at) and a `bootstrapped_at` column on `sync_state`. Push conflicts move out of the outbox into `conflicts` in the same transaction; applied mutations leave the outbox and refresh the mirror row version. Conflict count/list/resolve queries exist for the future UI.

S7. HTTP client. `SyncHttpClient` built on the existing blocking reqwest dependency: base URL, bearer token, request timeout, `/v1/sync/bootstrap|push|pull`. Non-2xx maps to a typed error with status and a bounded body snippet; never echoes the token. Wire shapes match `apps/fin-api/src/fin_api/schemas.py` (PushRequest mutations max 100 with mutation_id/client_id/entity/entity_id/op/base_version/payload).

S8. Quality. Tests: fake `SyncApi` for engine paths (bootstrap, push loop, conflicts, pull pagination, failure atomicity, loop guards), conflict store queries, HTTP client request/response against a std TcpListener mock including a 401 and a malformed body. All previous tests stay green; fmt, clippy -D warnings, cargo test and cargo build pass with the Flatpak GNOME SDK sysroot; reqwest stays the only HTTP dependency (already in Cargo.toml, blocking + json + rustls).

| T2 | S5-S8 | delegated | in progress | apps/fin-desktop/src-tauri/src/local |

L4: Slice 2 reviewed under RDD (risk/resilience/reliability lenses; approved and acknowledged). The CRITICAL bootstrap FK finding was refuted by the refuter. Applied follow-ups from the review in the same feature: `SyncHttpClient` rejects plaintext http for non-loopback hosts; the bootstrap response requires every entity array before the destructive replace; pull applies changes at an equal version (server-authoritative) so a push's change lands its payload, with a push-then-pull engine test; replay remains state-idempotent. 51 lib + 16 bin tests.

### Slice 3 — Tauri command layer

S9. Commands. A managed `LocalState` wraps one `LocalStore` behind a `Mutex`. Tauri commands: `local_status` (pending count, pending conflicts, last_seq, bootstrap_done), `local_list` (active rows for one entity as JSON), `local_conflicts`, `local_resolve_conflict`, and `local_sync` (base URL + access token, runs the existing `SyncRunner` with `SyncHttpClient` off the UI thread). Errors are typed strings with no token content.

S10. Store queries. Add a list-active query per entity to the local store (ordered, bounded) so the command layer can return rows without new SQL outside the store.

S11. Enable `app.withGlobalTauri` in `tauri.conf.json` so the same-origin web build can feature-detect and call the commands; no React change in this slice.

S12. Quality. Tests for the command functions against a temporary store: status, list, conflicts, resolve, and a sync command with a fake or refused transport; `main.rs` registers the commands and manages the state. fmt/clippy/test/build green with the SDK sysroot.

### Slice 4 — offline write commands

S13. Write commands. `local_create(entity, payload)`, `local_update(entity, entity_id, payload)` and `local_delete(entity, entity_id)` write the local mirror optimistically and queue the matching outbox mutation in one transaction, returning `{ entityId, mutationId, version }` (camelCase IPC). Creates generate a UUIDv7 id when the payload has none. Updates and deletes require an active mirror row. Invalid payloads are typed errors and leave mirror and outbox untouched.

S14. Atomic write path. A new store method applies the mirror change (through the existing `apply_change`) and enqueues the mutation inside one SQLite transaction, preserving the outbox coalescing rules (a second edit reuses the pending mutation id; a delete over a pending create cancels). The optimistic version is the version the pending mutation will produce (1 for a coalesced create, otherwise pending base + 1; row + 1 with no pending mutation), so a coalesced edit never speculates past the server; the pull's equal-version rule keeps the server payload authoritative later.

S15. IPC surface. The three commands are registered in `main.rs`; arguments use the existing camelCase binding; errors never echo tokens or full payloads.

S16. Quality. Tests: create/update/delete, two-update coalescing, delete-after-create cancellation, missing row, invalid payload rollback, version progression, outbox payload matches the mirror, and pinned JSON keys. 10+ new tests; the existing 52 lib + 30 bin tests stay green; fmt/clippy/build with the SDK sysroot.

L5: Slice 4 (offline writes) implemented with 56 lib + 45 bin tests. A reliability review found that repeated edits could leave the mirror above the version a coalesced mutation produces; edits now clamp to the pending mutation's version (create 1, otherwise pending base + 1), with round-trip, boolean-rollover, managed-key and pull-equal-version tests. The reliability lens then got stuck in the OpenCode transport (`lens_already_in_progress`, persisting after interrupt and withdraw), so the user chose to skip native review for this candidate; the preceding risk-lens review of the same slice had no findings.

### Slice 5 — web conflict UI and sync status

S17. Native bridge. A web module detects the Tauri global API (`window.__TAURI__.core.invoke`), wraps the local commands with typed helpers (status, list, create, update, delete, conflicts, resolve, sync) and reports availability; browser builds keep today's behavior unchanged.

S18. Sync bar. On authenticated pages, when the native bridge exists, a bar shows pending mutations and conflicts, a "Sync now" action calling `local_sync` with the API base (`import.meta.env.VITE_API_URL || location.origin`) and the in-memory access token, and the last result/error. It refreshes after sync. Hidden in the browser.

S19. Conflicts page. A `/conflicts` route lists pending conflicts (entity, entity id, reason, base/server version, created time) with a resolve action and an empty state; the nav entry appears only with the native bridge. The page explains that the local change was rejected and the server value is kept.

S20. Quality. Vitest tests with a fake `window.__TAURI__`: bridge detection and argument shapes, sync bar states (pending, syncing, error), conflicts list/resolve, and the browser fallback (no bridge, no bar, route guard). Typecheck, test and build stay green.

L6: Slice 5 (web conflict UI and sync bar) implemented: `src/lib/native.ts` bridge over `window.__TAURI__.core.invoke`, `SyncBar` (pending/conflicts, manual sync with the in-memory token) and `/conflicts` page, all bridge-gated. 25 new Vitest tests (105 total), typecheck and build green. The local write helpers are exported but no page calls them yet.

### Slice 6 — offline-first data layer

S21. Offline gate. The web request layer keeps today's HTTP behavior when online. Only with the native bridge and `navigator.onLine === false` does it serve mirrored reads and queue writes locally; any other path fails with a clear "offline" error naming the feature.

S22. Mirrored reads. GET /v1/accounts, /v1/categories (including `kind`), /v1/transactions (filters from/to/account_id/category_id/q, limit and an opaque local cursor), /v1/subscriptions, /v1/budgets and /v1/goals return the mirror rows in the API response shapes and order, with a clear error if the mirror was never synced.

S23. Queued writes. POST/PATCH/DELETE for accounts, categories, transactions, subscriptions, budgets and goals apply optimistically through the local commands and return the updated mirror row: translate API-only fields (account `archived` -> `archived_at`) and reject unsupported patches. A Rust `local_get` command returns one mirror row by entity and id.

S24. Sync lifecycle. The sync bar auto-syncs once when mounted online and again when the browser comes back online (plus the manual button), so the mirror is current before the user goes offline.

S25. Quality. Vitest tests cover the offline gate, each mapped read/write, cursor/filter semantics, the offline error and the auto-sync trigger; Rust tests cover `local_get`. Online behavior, typecheck, build and the existing 105 tests stay green.

L7: Slice 6 (offline-first data layer) implemented: `local_get` in Rust, `offline.ts` gate on `navigator.onLine === false` + Tauri bridge, mirrored reads for the six entities with filters/cursor, queued writes, named offline errors, SyncBar auto-sync on mount and reconnect. 21 new web tests (126 total), 58 lib + 50 bin Rust tests. Fixed the archive payload: the outbox now sends the API's `archived` boolean and an unsynced create cannot be archived. Remaining: none in #27 except the environmental WebKit helper path; transaction edit/delete is not offered online either, so the web client only creates them.
