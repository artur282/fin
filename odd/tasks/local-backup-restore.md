# local-backup-restore

Objective: let a local-only Fin profile export its ledger to a versioned JSON file and restore it without a server, with validation and an atomic destructive replace. Issue: #42. Branch: `main`. Delivery: work-unit commits on `main`. Runners: `make check`, `make android-check`, `cargo test` in `apps/fin-desktop/src-tauri`, `npm run typecheck && npm run test` in `apps/fin-web`.

## Specs

S1. Backup document. A local profile exports a UTF-8 JSON file named `fin-backup-YYYY-MM-DD.json` with this envelope:

```json
{
  "app": "fin",
  "kind": "fin-local-backup",
  "schema_version": 1,
  "exported_at": "2026-12-14T10:00:00Z",
  "app_version": "0.1.3",
  "profile": { "profile_id": "<uuid>", "base_currency": "EUR" },
  "accounts": [],
  "categories": [],
  "transactions": [],
  "subscriptions": [],
  "budgets": [],
  "goals": []
}
```

Each array uses the server `*Out` projection in snake_case: `id`, all entity fields, `version`, `created_at` and `updated_at`. No tombstones, `deleted_at`, tokens, passwords, refresh cookies, device data or `user` object. Arrays are ordered by `created_at, id`.

S2. Portable projection. `version` is normalized to at least 1 on export and restore (Android local rows use 0). `rollover` is a JSON boolean; Room/SQLite store it as an integer. Timestamps are ISO-8601 UTC strings. UUIDs are canonical lowercase. The same file restores on Android and desktop.

S3. Validation and limits. The importer rejects, before touching the ledger: files over 10 MiB; invalid JSON; wrong `app` or `kind`; `schema_version` other than 1; a server `DataExport` (it carries `user` and no `profile`); duplicate ids; non-canonical UUIDs; currencies outside `^[A-Z]{3}$`; invalid dates; invalid enums; zero transaction amounts; negative or zero budget/subscription/goal amounts; dangling `account_id`, `category_id` or goal `account_id`; missing category parents or cycles. Errors name the offending path and row.

S4. Atomic restore. A restore validates the whole document first, then replaces accounts, categories, transactions, subscriptions, budgets and goals in one transaction. On any failure the existing ledger, outbox, profile, sync cursor and conflicts remain byte-for-byte unchanged. On success it clears the outbox, conflicts and sync cursor, replaces the ledger, and re-enqueues one `create` (base version 0) per restored row so a later connect-to-empty-server upload pushes the restored data. It keeps the device `profile_id` and adopts the backup `base_currency`.

S5. Local-only surface. Export and restore are available only when the profile mode is `local`. A `server` profile keeps using the server export and receives a typed message that names the feature and asks to use the server. The browser web build has no local profile and is unchanged. `/v1/export` and server sync semantics are not modified.

S6. Android UI. Settings shows a **Backup** card only for a local profile. **Export backup** opens `ActivityResultContracts.CreateDocument("application/json")`, writes the document and reports success or a typed error. **Restore backup** opens `ActivityResultContracts.OpenDocument()`, reads at most 10 MiB, shows the preview counts, and requires a destructive confirmation before replacing. The card uses the existing Señal components. No Room schema migration is added.

S7. Desktop UI. Settings shows the **Backup** card only for a local profile. **Export backup** downloads the JSON through a Blob. **Restore backup** reads a file input, caps it at 10 MiB, shows preview counts, and requires a destructive confirmation before invoking `local_restore_backup`. The Tauri commands `local_export_backup` and `local_restore_backup` are registered. The server export card is unchanged.

S8. Destructive replacement guard. The existing **Use server data** confirmation on Android and desktop offers an **Export backup** action before the destructive replacement; the user can still cancel. No local profile delete UI exists, so this is the guarded destructive path.

S9. Documentation. Update `docs/local-first.md`, `docs/decisions/0007-local-first-clients.md`, `README.md`, `ROADMAP.md`, `apps/fin-android/README.md` and `apps/fin-desktop/README.md` with the backup format, the restore contract and the plaintext-at-rest warning.

S10. Quality. Every new behavior has a test: Android round-trip, invalid/unsupported file, atomic failure and outbox clearing; desktop round-trip, refusal for a server profile, atomic failure and cursor/outbox reset; web local-only card, download, confirmation, cancel and typed error. Existing suites stay green: `make check`, `make android-check`, `cargo test` in `apps/fin-desktop/src-tauri`. UI copy is English.

## Assumptions

- A1. Restore replaces, never merges. There is no partial import.
- A2. The device profile id stays device-specific; two devices never share an identity.
- A3. The backup is plaintext JSON. Encryption at rest is a separate feature.
- A4. Re-enqueued creates are the mechanism that keeps a later connect-to-empty-server upload working.
- A5. Android and desktop use the same envelope; no schema migration is needed for the backup itself.
- A6. `AccountCreate` has no `archived` field; a restored archived account keeps `archived_at` locally and its queued create uploads it active. Re-archive it after the first sync. Supporting archived creates on the server is a follow-up.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | tracking | inline | done | issue #42, this document |
| T2 | S1-S6, S8 Android, S10 Android | delegated | done | format/parser/repository, Settings/Connect cards; 131 JVM tests, assembleDebug; export cap; no Room schema change |
| T3 | S1-S5, S7-S8 desktop, S10 desktop | delegated | done | `local/backup.rs` + commands; 89 lib + 63 bin (+1 ignored); clippy `-D warnings` green; reviewed, export cap corrected |
| T4 | S7 web UI and tests | delegated | done | Backup card + ConnectServerForm guard; 198 web tests, typecheck/build green |
| T5 | S9 docs, ADR, README/ROADMAP | inline | done | ADR 0008, local-first guide, README, ROADMAP, Android/desktop READMEs |
| T6 | S10 full verification and commits | inline | done | code 00152b1, c3d62e1, 9ea2dd1, 363b5e0; docs commit this changeset; make check 64/193/80/198, cargo 89+63+1, android 131; clippy/diff clean; review-7d1f1033e4957a79 approved/acknowledged; Android medium/under budget |

## Log

L1 (user, verbatim): "si continua con las nuevas funcionalidades"

L2 (context, 2026-12-14): the approved recommendation list included local backup/export: the local profile is the source of truth, but full export is server-only and the guide asks for a device backup without a way to create one.

L3 (exploration, 2026-12-14): server `/v1/export` is `DataExport` in `apps/fin-api/src/fin_api/schemas.py:687` with entity projections from `entities.py:67-157`; reuse the entity arrays, not the `user` envelope. Android Room is v2 with eight tables; `LocalStore.replaceFromBootstrap` is the atomic-replace precedent, `PayloadMapping` already maps snake_case payloads, and no ActivityResult file picker exists yet. Desktop SQLite is v3 with STRICT tables; `replace_snapshot_in` and `order_categories` are the atomic/FK-safe precedents; `apply.rs` requires `version >= 1` and a boolean `rollover`. Web `SettingsPage` already has a server export card and a `LocalSettings` branch; `/v1/export` is online-only.

L4 (design decisions, 2026-12-14): version is normalized to at least 1; `rollover` is boolean in the file; the profile id stays the device's; the backup base currency is adopted; restore clears outbox/conflicts/cursor and re-enqueues creates; restore is local-profile-only; the backup is capped at 10 MiB.

L5 (desktop/web implementation, 2026-12-14): new `local/backup.rs` exports the versioned document and restores it in one transaction; `local_export_backup`, `local_backup_preview` and `local_restore_backup` are registered; the Settings card downloads a Blob, caps the input at 10 MiB, previews and confirms; the `Use server data` form offers `Export backup`. Verified `cargo test` 87 lib + 63 bin (+1 ignored), `npm run typecheck && npm run test` 198 tests. Two pre-existing desktop clippy warnings were fixed (unused import and test-only list helpers) to keep the CI gate green.

L6 (Android implementation, 2026-12-14): `LocalBackupFormat`, `LocalBackupParser`, `LocalBackupRepository`, `BackupViewModel` and the SAF actions; Settings and Connect cards; export/restore are local-only and no Room migration was added. `LocalStore.replaceLedger` runs in one transaction with an identity guard, resets the cursor, clears the outbox/conflicts and re-enqueues one create per row. Verified `./gradlew --no-daemon --no-build-cache :app:cleanTestDebugUnitTest :app:testDebugUnitTest` 129 tests and `assembleDebug`. The parser rejects non-UTC offsets and negative versions, matching desktop.

L7 (seam, 2026-12-14): `make check` green (64 py-core, 193 API, 80 CLI, 198 web), `cargo test` 88 lib + 63 bin (+1 network ignored), `make android-check` 130 JVM tests and assembleDebug, `cargo clippy --all-targets -- -D warnings` green, `git diff --check` clean. No server export or sync semantics changed.

L8 (correction batch, 2026-12-14): the independent verifier found S4 blocked because the desktop restored account create queued `archived` and `AccountCreate` forbade it, and S9 blocked because ADR 0007 and the top-level docs lacked the backup contract. The outbox now omits `archived` on an account create (it still translates it on update), so the create payload matches `AccountCreate` and the server/sync surface stays unchanged; the local mirror keeps `archived_at`, and A6 records that an uploaded archived account is created active. The desktop regression test and Android payload test pin the create keys. ADR 0007 has an amendment, README/ROADMAP name the file, atomic restore, plaintext warning and 10 MiB cap. Android now rejects non-null `deleted_at` and confidence outside 0..100, and adopts the base currency before the ledger with a revert on failure. Gates after the batch: make check 64/193/80/198; cargo test 88+63+1; Android 130; clippy and diff check clean. See L9 for the blocker recheck, review and commits.
L9 (review and commits, 2026-12-14): the 5.6k-line feature commit exceeded the native lens context budget, so the work was committed as Android 00152b1 and desktop/web c3d62e1. The desktop assess was high; the user granted the candidate review. The four-lens review found a CRITICAL export cap (a ledger could export above 10 MiB and then fail restore); the refuter corroborated both reports. The bounded correction 9ea2dd1 caps the desktop export at the same pretty-printed byte threshold, and the targeted validator passed; review-7d1f1033e4957a79 was approved and acknowledged, authority burned. The same cap was applied to Android in 363b5e0; its assess is medium/under budget. The independent S4/S9 recheck resolved both. Final gates: make check 64/193/80/198; cargo test 89+63+1; android-check 131; clippy and diff check clean. Non-blocking follow-ups: duplicated cap constants, multi-page export test, archived account upload (A6), and export download acknowledgement.
