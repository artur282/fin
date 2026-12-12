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
