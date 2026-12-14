# Android account management (issue #47)

Branch: main. Delivery: feature commits on main. Test runner: make android-check.

## Specs

- S1. Add AccountsRepository mirroring MovesRepository: create/update/archive/unarchive accounts with validation (name 1..120, type enum, 3-letter currency, institution <=120, int64 opening balance), outbox coalescing and create/update payload rules; reject currency change when account has transactions.
- S2. UI reachable from Home/Account detail: create account, edit account, archive/unarchive and an archived/all accounts entry; local mode updates immediately; server mode uses the same outbox/mirror then sync; no Room schema change.
- S3. JVM tests cover repository create/edit/archive/validation/coalescing and payload contracts; make android-check green; Android README limits updated.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 | delegated | completed | AccountsRepository + accounts UI + README limits; AccountsRepositoryTest/AccountsViewModelTest; make android-check green |

## Log

L1 (user, verbatim): "que cosas quedan pendientes y que mejoras o funcionalidades me recomiendas agregar?" / "implementa todo eso usa varios agentes para agilizar"

L2 (exploration, 2026-12-14): Android has only Home/Moves/Reports/Settings tabs, read-only AccountDetail; AccountEntity/DAO/PayloadMapping already complete; seed only creates Cash. API AccountCreate/Update shapes known.

L3 (T1, 2026-12-14): Added AccountsRepository (create/update/archive/unarchive, API validation, currency change blocked while live transactions exist, create/update payload contracts, coalescing; unsynced create archive queues create + update on base version 1). Added AccountsViewModel, account form dialog, Accounts list with All/Active/Archived filters and archived label, Home New account/All accounts/Archived entries, Account detail Edit/Archive/Unarchive actions; server mode triggers sync after writes; no Room schema change. Added AccountsRepositoryTest and AccountsViewModelTest. Updated apps/fin-android/README.md limits and layout. Verification: make android-check green.
