# fin-parallel-next

Objective: run three independent next slices in parallel — commit-order-safe sync (#24), data export/delete, and the Android Compose scaffold with Señal. Desktop Tauri is deferred because this machine lacks WebKitGTK/GTK development libraries.

## Specs

S1. Sync commit order (#24). `apply_mutation` must serialize change-log inserts per user with a transaction-level PostgreSQL advisory lock (`pg_advisory_xact_lock(hashtext(user_id))`) acquired after the idempotency replay check and before any write; the lock is held until commit, so a lower `seq` can never commit after a higher one. A two-connection test proves the second mutation blocks until the first commits, the seqs are contiguous in commit order, and pull returns both. Existing sync tests stay green.

S2. Data export and delete. `GET /v1/export` returns a JSON document with `schema_version: 1`, `exported_at`, the user (no password), accounts, categories, transactions, subscriptions, budgets and goals. It must never include provider keys, refresh tokens or devices. `DELETE /v1/me` deletes the authenticated user and all cascaded data after verifying the current password and a `confirm: "DELETE"` body; wrong password or confirmation is a 400; success is 204; the token stops working. The web Settings page enables Export (downloads JSON) and Delete (inline password + confirmation, then sign out) instead of the disabled placeholders. Tests cover isolation, counts, no secrets, wrong password and post-delete login.

S3. Android scaffold. New `apps/fin-android` Kotlin + Jetpack Compose app with the Señal tokens (white/black/signal red, Archivo if available, zero radius/flat surfaces), a login screen using `POST /v1/auth/login`, token storage (DataStore/EncryptedSharedPreferences), and a read-only dashboard using `GET /v1/accounts/balances` and `GET /v1/reports/monthly`. Ktor client + kotlinx.serialization, Material 3, configurable base URL (default `http://10.0.2.2:8000` for the emulator). Build `assembleDebug`; no Room/WorkManager/offline outbox in this scaffold yet, and say so in the README.

## Assumptions

- A1: Android is a first scaffold, not milestone #16 complete; Room/WorkManager sync comes later.
- A2: Desktop Tauri needs `libwebkit2gtk-4.1-dev` and `libgtk-3-dev`, absent here; its scaffold waits.
- A3: The three units have disjoint edit surfaces; the parent owns git, root Makefile/CI and final verification.
- A4: The user's uncommitted repo-split edits must not be staged.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | delegated | done | advisory lock + two-session test, commit d430c42 |
| T2 | S2 | delegated | done | export/delete API + web Settings, commit 212051c |
| T3 | S3 | delegated | in progress | Android Compose scaffold + assembleDebug |

## Log

L1 (user, verbatim): "continua despliega varios agentes para hacerlo mas rapido"

L2: Decision — parallelize #24, export/delete and the Android scaffold. Desktop is deferred because the local toolchain lacks WebKitGTK/GTK; the Señal tokens are already ready for it.

L3: T1 complete and verified by the parent (12 focused tests green against fin_test_sync_order). `apply_mutation` takes `pg_advisory_xact_lock(hashtext(user_id))` after the replay lookup; a two-connection test proves the second mutation blocks, seqs are contiguous in commit order and pull cannot skip. Committed d430c42; ADR 0006, reviewer guide and ROADMAP updated.

L4: T2 complete and verified by the parent (5 API tests against fin_test_data, 80 web tests, typecheck). Export returns the six user-scoped entities with no secrets; delete verifies Argon2 password + exact DELETE, cascades and invalidates the session; Settings now downloads the JSON and exposes the gated delete form. Issue #26 tracks it. T3 (Android) still running.
