# fin-android-screens

Objective: close the remaining #16 UI gap — account detail and transaction detail — on top of the offline Room/sync slice. The physical-device and Room-migration checks stay as acceptance gaps.

## Specs

S1. Account detail. Tapping an account on Home opens a Señal detail screen with the account name, type, institution, currency, local balance (opening balance + live Room transactions) and that account's transactions, newest first. It reads Room (offline) and has a back action.

S2. Transaction detail. Tapping a Moves row opens a detail screen/dialog with date, signed amount, counterparty, description, category, account and notes, plus pending/conflict state. Actions: Edit (existing form), Delete (existing confirmation) and Close/back. No silent edits.

S3. Navigation. MainShell keeps a detail target; the bottom bar is hidden while a detail is open; system back returns to the list. No new dependencies and no change to sync/outbox behavior.

S4. Quality. Existing 34 JVM tests remain green; `./gradlew :app:assembleDebug :app:testDebugUnitTest` passes. Señal tokens only. No data-layer or Gradle changes.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1-S3 | delegated | in progress | UI worker on apps/fin-android/.../ui |
| T2 | S4 | inline | pending | parent build/tests, docs, commit, CI, issue #16 |

## Log

L1 (user, verbatim): "continua"

L2: Remaining #16 UI: account detail from Home and transaction detail from Moves. The worker owns only the UI package; data/db, sync, Gradle and tests stay read-only for it.
