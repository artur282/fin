# fin-android-local-parity

Objective: make the Android local profile (standalone, no server) expose and run every web/desktop feature: categories, budgets, goals, subscriptions, forecast, plan, framework, AI providers/Ask/summary/anomalies/OCR, CSV imports, receipts and reports cards. Branch: `main`. Issue: #106. Delivery: ask-on-risk. Test runner: `./gradlew --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` in `apps/fin-android`; `make check` at closure.

## Specs

S1. No server gate. In local mode the More tab shows the same Planning, AI and Data sections as server mode (Budgets, Goals, Subscriptions, Forecast, Plan, AI Ask, AI providers, Receipts, Imports, Framework, Categories) and never shows the "Server features / need a connected server" card or asks the user to connect a server. Every one of those screens opens and works without a server or token.

S2. Room schema v4 mirrors the current API fields: category `bucket`, subscription `direction`, goal `priority`, transaction `transfer_id`, FX rate `source`. A 3→4 migration preserves existing rows with defaults (`expense`, `100`, `manual`, null), and server sync/bootstrap/pull payloads map the new fields both ways. Local-only tables hold planning settings, planned events, reminders, investments, goal milestones, framework documents, local AI providers and local import previews; they are device-local and never require a server.

S3. Local CRUD and computed reads for existing features:
- Categories: create/update (name, kind, bucket)/delete with API validation messages; writes update Room and queue outbox mutations.
- Budgets: list, status (week/month/quarter/year windows), local suggestions (3-month average rounded to 100 minor units) and create/update/delete with validation; writes queue outbox.
- Goals: list with computed progress from the linked account balance, create/update/delete (name 1..120, positive target, 3-10 uppercase alphanumeric currency, target date not past, currency must match linked account) and priority; writes queue outbox.
- Subscriptions: list, manual create/edit (merchant, positive amount, currency, cadence, direction expense|income, next renewal, status), local detection (server rules), status update and delete; writes queue outbox.
- Transactions created from AI drafts/receipts/imports go through the same local write path (Room row + outbox create) with the API sign/account/category validations.

S4. Local Forecast: 3/6/12-month projection in a chosen currency (blank = base) computed from local transactions and subscriptions with the server's formulas, renewals, FX conversion metadata, note and same validation/error text.

S5. Local Plan and Framework. Plan computes allocation (50/30/20 settings + pocket), runway, projection with recurrences/scenarios, plan vs real and supports planning settings update, planned events create/settle/post/delete, reminders create/complete/delete and investments create/delete with totals. Framework parses a .md/.txt document deterministically (Spanish/English, same draft shapes and warnings as the server) optionally augmented by the configured AI provider, stores the latest document, and applies selected sections to the local ledger once, returning the server apply-result counts.

S6. Local AI. AI providers can be added, tested, listed and removed on device; metadata lives in Room and API keys only in Android Keystore-backed EncryptedSharedPreferences (never logged or echoed). Ask, monthly summary, anomaly explanation, OCR and optional framework parsing call the configured provider directly (OpenAI-compatible incl. OpenCode, Anthropic, Gemini, mock) from the device with safe errors; Ask builds the local ledger context, validates citations and returns validated drafts (create_transaction, create_subscription, create_goal, create_budget, create_planned_event) that Confirm applies locally. With no provider configured the UI says to configure AI providers, never to connect a server; deterministic summary, anomalies and OCR category suggestion still work. First-run onboarding accepts an AI provider/key in local mode too.

S7. Local data tools and reports. Imports infers the CSV mapping (delimiter, columns, date format), previews rows with duplicate/error reporting and commits creating local transactions. Receipts OCR calls the configured provider, suggests a category and duplicates, and creates the local transaction with expense/income direction. Reports in local mode shows the AI monthly summary and anomalies cards (deterministic + optional AI explanation).

S8. Connecting later still works: outbox mutations from local feature writes upload to an empty server and the mirror stays consistent. Local-only tables are documented as device-local. Backups still restore the seven synced entities (new columns preserved where the format already carries them, defaults otherwise).

S9. Tests and docs: unit tests cover every new local computation/repository (formulas, framework parser, imports, AI provider store/prompt parsing with a fake HTTP engine, local FeatureApi/PlanningApi, migration 3→4, UI wiring for local mode). Android `assembleDebug`, `testDebugUnitTest` and `compileDebugAndroidTestKotlin` are green; `make check` stays green. README, apps/fin-android/README.md, docs/local-first.md and ROADMAP.md describe local Android parity and its remaining limits. Commits on `main` linked to #106; close the issue and release after it is closed.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S2, S8 | inline | done | Room v4 schema + `MIGRATION_3_4`, DTO/PayloadMapping/LocalStore/backup foundations; `Migration23Test` chain and `MigrationTest.migrates3To4...` compile |
| T2 | S3, S4 | delegated (parallel) | done | `LocalFormulas.kt` + `LocalFormulasTest.kt` (19 tests green) |
| T3 | S5 | delegated (parallel) | done | `LocalFrameworkParser.kt` + `LocalFrameworkParserTest.kt` green in full suite |
| T4 | S7 | delegated (parallel) | done | `LocalImports.kt` + `LocalImportsTest.kt` (20 tests green) |
| T5 | S6 | delegated (parallel) | done | `LocalAiKeyStore/LocalAiClient/LocalAiPrompts/LocalAiParsing/LocalAiRepository` + `LocalAiClientTest`/`LocalAiRepositoryTest` (40 tests green); parent added `period` to `AIProposedActionDto`/parser |
| T6 | S1, S3-S7 | inline | done | `LocalEntityWriter`, `LocalFeatureApi` (FeatureApi+PlanningApi), `AppContainer`/`FinRoot`/`MoreScreen`/`Onboarding`/`Reports` wiring, subscription CRUD UI, Ask drafts for all 5 kinds, goal metrics, weekly budgets UI, i18n, `LocalEntityWriterTest` (7 tests), `LocalFeatureApiTest` (8 tests); full suite 370 tests green |
| T7 | S9 | inline | in progress | Docs updated; Android `assembleDebug` + `testDebugUnitTest` (370) + `compileDebugAndroidTestKotlin` green; `make` unavailable on this Windows host (no Python/web/CLI files changed); commit/release pending |

## Log

L1 (user, verbatim): "en la aplicacion de android me dice que debo conectarme a un servidor para acceder a funciones @pasted-image-1.png la aplicacion android debe funcionar por si solo y debe contener todoas las funciones que la principal web y escritorio"

Screenshot (verbatim): "MÁS — HERRAMIENTAS DE PLANIFICACIÓN, IA Y DATOS — FUNCIONES DEL SERVIDOR — Presupuestos, metas, suscripciones, pronóstico, plan, marco, IA, recibos e importaciones necesitan un servidor conectado. Conectá un servidor desde Ajustes para usarlos."

L2: Issue #106 opened. Scope decision: implement the local feature layer behind the existing FeatureApi/PlanningApi interfaces so every existing More/Plan/Framework screen works unchanged in local mode; AI uses the user's provider key stored on device; server-only auth/export/recovery/device management stay server features (local profile uses local backup).

L3 (implementation): T1 inline added schema v4 fields/tables, migration, DTOs, sync mapping, backup format/parser/repo, LocalStore, LocalPeriods week, LocalLedgerRepository transfer exclusion/weekly budgets, FxRatesRepository source, MovesRepository externalId/source. T2-T5 delegated in parallel with disjoint surfaces (LocalFormulas, LocalFrameworkParser, LocalImports, LocalAi*). T6 inline added LocalEntityWriter (outbox-coalescing categories/budgets/goals/subscriptions with API validation), LocalFeatureApi (implements FeatureApi + PlanningApi: categories, accounts, budgets/status/suggestions, goals with computed progress/metrics, subscriptions CRUD/detect, forecast, AI providers/Ask/summary/anomalies/OCR, imports infer/preview/commit with duplicate skipping, transactions, planning allocation/runway/projection/planVsReal/settings/planned events/reminders/investments, framework parse/latest/apply), AppContainer/FinRoot/MoreScreen local wiring, local onboarding AI provider, Reports AI cards in local mode, subscription create/edit/cancel UI, Ask draft Confirm for transactions/planned events/subscriptions/goals/budgets (with `period`), goal required-monthly line, week budgets in the form, Spanish dictionary entries. Docs updated in README, apps/fin-android/README, docs/local-first, ROADMAP.

L4 (verification): `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` -> BUILD SUCCESSFUL, 370 tests across 47 classes, 0 failures. Fixed integration issues: MoveInput source default, duplicate private payload class names, missing subscription imports in viewmodels, backup key-set expectations for new fields, Migration23Test migration chain 2->3->4, OnboardingViewModel local step when api is null. `make check` could not run because `make` is not installed in this Windows shell; no Python/web/CLI files were changed. Remaining gaps documented: linked transfers, PDF imports locally (CSV only), learned AI category rules/categorization endpoints, goal-milestones UI, full server export, device/session management and password reset; local planning/framework/AI/import tables are device-local and not uploaded by the seven-entity outbox.

L5 (final): T7 pending commit/release.
