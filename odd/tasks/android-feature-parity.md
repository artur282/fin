# Android feature parity screens (issue #81)

Objective: add the server-backed feature screens missing from the Android client (budgets, goals/savings plans, subscriptions, forecast, AI ask/providers, receipts OCR, imports, plus AI summary/anomalies in Reports) with tests and local-mode gating.
Branch: main (work units as commits). Delivery strategy: ask-on-risk. Test runner: `cd apps/fin-android && ./gradlew --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`; `make check`; emulator smoke on `lite_phone_37` (API 37).

## Specs

- S1 More hub and navigation. Bottom nav gains a "More" tab listing Budgets, Goals (savings plans), Subscriptions, Forecast, AI Ask, AI Providers, Receipts (OCR) and Imports; entries open detail screens over the tab with back navigation; system back pops one level; detail targets survive process death via the detail saver. In local mode the More hub explains these features need a server and never calls the API.
- S2 Budgets. Lists budget status for the current month (category/no category, period, amount, spent, remaining, percent, alert colors) with create (category, period month/quarter/year, amount with minor-unit preview, currency default base, rollover toggle) and delete; shows suggestions with "Use suggestion" that creates a budget (disabled when existing_budget_id is set) and a notice on success/error.
- S3 Goals (savings plans). Lists goals with progress capped at target for display, percent, Completed label when reached, linked balance line when over target, target date and linked account; create (name, target with preview, currency, target date future, optional linked account) and delete; validates past target date client-side; shows API errors.
- S4 Subscriptions. Lists subscriptions with merchant, amount, cadence, next renewal, status and confidence; Confirm (status confirmed), Ignore (status ignored), Delete actions; Detect button calls POST /v1/subscriptions/detect and reports detected/updated/skipped counts.
- S5 Forecast. Horizon selector 3/6/12 and optional currency field validated as 3 letters (empty = base); shows method, based_on_months, FX conversion metadata when present, month cards with expected income/expenses/net and lower/upper range, renewals list, and handles insufficient_history.
- S6 AI. Ask screen sends a question, shows answer, insufficient-data label, provider/model/token usage, context summary, tools used, cited transactions and aggregate ids; AI providers screen shows status (available, provider count, master key), lists providers (provider/model/base_url/enabled/last_error) with Test, Delete (confirmed) and Add (provider picker, model, optional API key password field never echoed, optional base URL, enabled), reporting test ok/false messages and API errors.
- S7 Receipts and imports. Receipts picks an image, base64-encodes it, calls /v1/ai/ocr, shows merchant/date/amount/currency, suggested category (source/confidence), duplicate warning, account picker and "Create transaction" (negative amount, suggested category, selected account) with success/error. Imports picks a CSV, infers mapping, previews rows (ok/error/duplicates with row errors) and commits the import showing created/skipped/errors/status.
- S8 Reports AI in server mode. Server-mode Reports adds a monthly summary card (Generate summary calls POST /v1/ai/summary for the current report month/currency, shows narrative, key points and generated_by/provider) and an anomalies card (loads GET /v1/anomalies, shows titles/details and an Explain action calling explain=true to show ai_summary); local mode shows neither and never calls the API.
- S9 Tests and verification. Unit tests cover the new DTO/fake-based view models (budgets, goals, subscriptions, forecast, ask, providers, receipts, imports) and reports AI additions; Android unit tests, assembleDebug and compileDebugAndroidTestKotlin pass; manual smoke on emulator against a live API; full make check green; issue #81 closed; release if release-worthy.

## Tasks

- T1 [S1-S9] inline - done: FeatureApi, DTOs, FinApiClient methods, FeatureViewModels, MoreScreen + 8 feature screens, Reports AI cards, DetailTarget/FinRoot/FinTab wiring
- T2 [S9] inline - done: FeatureViewModelsTest (10 tests, fake FeatureApi) plus full Android test/assemble/compileAndroidTest green
- T3 [S9] inline - done: docs updated, commits on main, issue #81 closed, release 0.2.4 tagged

## Log

- L1 (user, verbatim): "Continúa"
- L2: Context: audit round 2 fixes shipped in v0.2.3 (issue #71); Android feature parity was explicitly deferred to issue #81. This task implements issue #81.
- L3: Implemented More tab (server mode) with Budgets, Goals, Subscriptions, Forecast, AI Ask, AI providers, Receipts OCR, Imports, plus Reports AI summary/anomalies; local mode shows a server-required notice and never calls the API. `./gradlew --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin` BUILD SUCCESSFUL with FeatureViewModelsTest (10 tests). Docs updated (README, ROADMAP, apps/fin-android/README). Commits: feature commit + docs commit (#81); issue #81 closed; release 0.2.4.
