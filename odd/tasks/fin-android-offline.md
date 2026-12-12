# fin-android-offline

Objective: complete the Android milestone #16 on top of the Señal scaffold — Room local store, WorkManager sync, an offline outbox, transaction list/create/edit/delete and explicit conflict handling. Branch: `main`. Runner: `cd apps/fin-android && ./gradlew :app:testDebugUnitTest :app:assembleDebug`.

## Specs

S1. Local store. Room database (schema v1) mirroring the six synced entities: accounts, categories, transactions, subscriptions, budgets, goals, plus `outbox_mutations` and `sync_state` (last_seq, last_sync_at, bootstrap_done). Entities keep the API fields (id, version, deleted_at, payload fields); money is Long minor units, dates ISO strings. DAOs expose Flows for reads and transactional writes. Tokens never enter Room. Database name `fin.db`.

S2. Sync engine. A repository/engine implements: bootstrap when `bootstrap_done=false` (GET `/v1/sync/bootstrap`, replace local rows, set last_seq); push pending outbox in batches of at most 100 (POST `/v1/sync/push`, mutation_id stable, base_version from the local row); apply `applied` (update local version/seq) and `conflicts` (mark the outbox row conflict, store server_version/server_payload); then pull changes since last_seq (GET `/v1/sync/pull?since=&limit=`, loop while has_more), apply each change to the local row in a transaction, set last_seq only after the batch is applied. Online failure keeps state and reports offline; a replay must not duplicate. `seq > last_seq`, never `+1`.

S3. Moves. Replace the placeholder with a real list from Room (newest first, account/category names, positive/negative colors per Señal) and a create/edit form (account, date, signed amount in minor units, counterparty, description, category). Create inserts a local row and one outbox `create` with a client UUID and base_version 0; edit inserts an `update` with the current version; delete inserts a `delete`. Local reads work offline; pending rows are marked. After a successful push the local version is updated.

S4. Background and manual sync. A CoroutineWorker (`SyncWorker`) with a network constraint runs push+pull through the same engine; enqueue a unique periodic work (6 hours) and a one-time work on login/app start. Settings (and/or Moves) exposes a manual `Sync now`, last sync time, pending count and conflict count. Backoff on transient failures.

S5. Conflicts. Conflicts are explicit: show a count/banner and a dialog listing entity, entity_id, server_version and reason; actions `Use server` (overwrite/delete the local row from server_payload and drop the outbox entry) and `Retry` (rebase base_version to server_version, keep the local payload, re-enqueue). Never auto-merge silently. A failed delete/update must leave the local row and outbox intact until resolved.

S6. Quality. JVM tests for the sync engine with fakes (bootstrap, push success, push conflict, pull/pagination, offline failure, replay), Room DAO tests with Robolectric (insert/query/outbox/transaction), existing Money/BaseUrl tests remain green. `assembleDebug` and `testDebugUnitTest` pass. README documents Room, WorkManager, outbox, conflicts and the remaining limits. Señal tokens only; no new palette.

## Assumptions

- A1: Single user; the API remains server-authoritative.
- A2: Room is not encrypted; tokens stay in EncryptedSharedPreferences. Device sandbox is the boundary for the local ledger.
- A3: Conflict UI is a bounded dialog/list, not a full field-by-field merge.
- A4: No category/account/budget/subscription editing in this slice; they are read-only mirrors used by Moves.
- A5: WorkManager runs when the app is alive or scheduled by the OS; no foreground service.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | delegated | pending | Room schema, DAOs, database |
| T2 | S2 | delegated | pending | Sync engine + outbox |
| T3 | S3, S4, S5 | delegated | pending | Moves CRUD, worker, conflict dialog |
| T4 | S6 | delegated | pending | tests, build, README |

## Log

L1 (user, verbatim): "Continúa"

L2: Decision — complete #16 (Android Room/WorkManager/offline) after the scaffold and the Señal/API work. Desktop #15 stays deferred because this machine has no WebKitGTK/GTK development libraries.
