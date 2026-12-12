# fin-android-migration

Objective: add the Room v1 -> v2 migration and the instrumented migration test that #16 still needs, plus persist the last sync error instead of keeping it only in memory.

## Specs

S1. Schema v2. `SyncStateEntity` gains `lastError: String?`; `FinDatabase` becomes version 2, registers `Migration(1, 2)` with `ALTER TABLE sync_state ADD COLUMN lastError TEXT`, and exports `app/schemas/.../2.json`.

S2. Persistence. The sync worker/engine writes the last failure message to `sync_state.lastError` and clears it on a successful sync; `SyncStatusViewModel` exposes the persisted value and Settings shows it.

S3. Migration test. An instrumented test creates a v1 database with `MigrationTestHelper`, inserts a `sync_state` row, runs the 1->2 migration, validates the v2 schema and asserts `lastError` is null and the existing fields survive.

S4. Quality. Existing 34 JVM tests remain green; `assembleDebug`, `testDebugUnitTest` and `connectedDebugAndroidTest` pass on `lite_phone_37`; no unrelated behavior changes.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 | delegated | in progress | data/db, data/sync, ui/sync/settings, androidTest, Gradle |
| T2 | S4 | inline | pending | parent verification, docs, commit, CI, issue #16 |

## Log

L1 (user, verbatim): "continua"

L2: Chose a small but useful v2: persist the last sync error in `sync_state` and test the migration. Physical-device verification remains the only other #16 gap.
