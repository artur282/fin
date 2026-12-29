# fin-ai-whole-app-camera

Objective: give Fin AI access to the whole app (planned events, investments, reminders, allocation, fx, goals, budgets, subscriptions) and let it propose creating missing accounts (any 3-10 char currency such as USDC/USDT/BTC, with type and opening balance) and categories as confirmable drafts instead of saying a currency does not exist; add direct camera capture to the AI chat on web and Android; follow modern AI chat UX (Gemini/ChatGPT/Claude layout) while keeping Señal. Branch: `main`. Issue: #113. Delivery: ask-on-risk. Test runner: API `uv run pytest -q` (PostgreSQL via Kiri), web `npm run typecheck && npm run test && npm run build`, Android `./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`.

## Specs

S1. Server Ask context covers the whole app.
- `build_context` (`apps/fin-api/src/fin_api/services/ai_gateway.py`) adds bounded compact lists: `planned_events` (status planned/pending, ordered by date, limit 20), `investments` (limit 20), `reminders` (not completed, ordered by due_date, limit 20), `planning` (`PlanningSettings`: needs/wants/savings pct + expected_monthly_income_minor when present). Amounts include `_formatted` fields via `format_minor`; existing accounts, categories, month report, budgets, goals, subscriptions, forecast, recent transactions, aggregates stay unchanged.
- Context stays bounded (no unbounded queries).

S2. Server Ask can propose creating missing accounts and categories.
- Proposed action kinds add `create_account` and `create_category` (schema, `_ASK_TOOL_NAMES`/`_ProposedActionDraft`, `_finalize_proposed_actions`, `AIProposedActionOut`, `_ASK_SYSTEM`).
- New optional action fields: `account_type` (`checking|savings|cash|credit_card|loan|other`) and `bucket` (`needs|wants|savings`); only exposed/required by kind (`create_account` requires `name`, valid 3-10 alnum `currency`, `account_type`; `amount_minor` is the opening balance magnitude with `direction` income as positive and expense as negative, 0 allowed; `create_category` requires `name`, `direction` income/expense maps to category kind, optional `bucket`).
- `_ASK_SYSTEM` states currencies are free 3-10 letter/digit codes (not a fixed list) and that when the user wants to register savings/money in a currency with no matching account, the assistant proposes a `create_account` draft (name, currency, account type, opening balance) instead of saying the currency does not exist; it may also propose `create_category`. Still no direct writes; user confirms each draft.
- Existing drafts/validation stay unchanged; `_ProposedActionDraft.amount_minor` allows 0 only where valid and continues rejecting missing/invalid fields for other kinds.

S3. Web drafts confirm account/category creation.
- `AIProposedAction` type adds the two kinds and optional `account_type`/`bucket`; `DraftCard` renders title/fields for account (name, currency, type, opening balance) and category (name, kind, bucket) drafts; `Confirm` calls `api.createAccount` / `api.createCategory` and shows the success message; `Dismiss` unchanged.
- Existing draft kinds keep working.

S4. Android drafts confirm account/category creation (server and local modes).
- `AIProposedActionDto` adds `account_type`/`bucket`; `AskViewModel.confirmDraft` handles `create_account` (`FeatureApi.createAccount` with name/type/currency/opening balance) and `create_category` (`FeatureApi.createCategory` with name/kind/bucket) with validation and user-facing success copy; `DraftCard` shows the new drafts.
- Android local AI (`LocalAiPrompts` schema/system prompt, `LocalAiParsing.finalizeProposedActions`, `LocalAiRepository` ledger) supports the same kinds and includes planned events/investments/reminders/allocation in the local Ask context when available via `LocalStore`.

S5. Web camera capture in Ask chat.
- Composer gets a camera button (`aria-label`/title localized) next to attach; when `navigator.mediaDevices.getUserMedia` exists it opens an in-app camera dialog with live `<video playsinline>` preview (environment facing preferred), a shutter button and cancel; capture draws to a canvas (longest side <= 1600 px), encodes JPEG (~0.85) as `photo-YYYYMMDD-HHMMSS.jpg`, validates against the existing 4-attachment / 5 MiB rules and adds it to the composer chips; stopping tracks on close/capture errors.
- When getUserMedia is unavailable the button falls back to a file input with `accept="image/*" capture="environment"`.
- Permission/unsupported errors show inline in the dialog/composer; existing attach flow, tests and 4-attachment cap unchanged.

S6. Android camera capture in Ask chat.
- Composer gets a camera button; it launches the system camera through `ActivityResultContracts.TakePicture` writing to a cache file shared via FileProvider (new `camera/` path in `file_paths.xml`); on success the JPEG is downscaled/compressed if needed to <= 5 MiB and added as an `image/jpeg` attachment through the existing `AskViewModel.addAttachment` rules (up to 4, 5 MiB); unavailable camera / read errors show inline; temp file cleanup after reading.
- Pure-Kotlin helpers for the camera filename and size validation are JVM-testable.

S7. Chat presentation closer to modern AI apps (Señal kept).
- Web Ask conversation renders assistant answers as chat messages (Fin AI marker, answer text, collapsible Sources/Context details with citations and context summary) and user turns as right-aligned bubbles with attachment thumbnails; composer keeps attach + camera + send.
- Android Ask shows image thumbnails (decoded from attachment base64) in composer chips and user bubbles where practical, keeping Señal tokens, 2 px borders, 0 radius, accessibility labels and Spanish i18n entries for every new string.

S8. Verification and closure.
- API tests cover whole-app context rows and `create_account`/`create_category` draft finalization (including USDC account with opening balance) and reject invalid ones; web tests cover camera helper, camera button fallback/dialog flow, and account/category draft confirm; Android JVM tests cover draft confirm, local prompt/parse finalization and camera helpers; builds/typecheck/gradle green.
- Docs updated where behavior is documented; commits linked to #113; issue closed when green; release decision in the log.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S2 | inline | done | `ai_gateway.py`: context adds `planned_events`, `investments`, `reminders`, `fx_rates`, `planning`; `create_account`/`create_category` drafts with `account_type`/`bucket`, zero amount allowed for the new kinds; `_ASK_SYSTEM` says currencies are not a fixed list and proposes `create_account` for missing USDC-style accounts; `schemas.py` `AIProposedActionOut` extended |
| T2 | S2, S8 | inline | done | `tests/test_ai_chat_actions.py`: new `test_ask_proposes_create_account_and_category_drafts` (USDC 1,500.00 opening balance, BTC 0, category bucket, invalid name dropped, prompt/schema assertions) and `test_build_context_includes_whole_app_sections`; 12 passed in file, full API suite 374 passed, ruff/format/mypy clean |
| T3 | S3, S5, S7 | inline | done | `askAttachments.ts` camera helpers (`cameraSupported`, `cameraPhotoFilename`, `cameraCaptureSize`, `cameraErrorMessage`, `captureCameraFrame` 1600 px JPEG); `AskPage.tsx` camera button + in-app dialog (getUserMedia, facing flip, shutter, track cleanup) with `capture="environment"` input fallback, account/category draft cards + `api.createAccount`/`api.createCategory` confirm, chat-style AnswerCard with collapsible Sources/Context; i18n entries/patterns; `askAttachments.test.ts` 6 tests + AskPage 3 new tests; web typecheck, 420 tests and build green |
| T4 | S4, S6, S7 | inline | done | Android `AIProposedActionDto` `account_type`/`bucket`; `AskViewModel` confirms `create_account`/`create_category`; local AI prompt/schema/parser/context (planned events, investments, reminders, planning); `AskScreen` camera button (system camera via FileProvider cache `camera/`, JPEG downscale to 5 MiB) + draft card UI; `file_paths.xml`, manifest IMAGE_CAPTURE query, Spanish dictionary; `AskUiTest`, `FeatureViewModelsTest`, `LocalAiRepositoryTest` updated; Android gate 69 suites / 538 tests / 0 failures, assembleDebug and compileDebugAndroidTestKotlin green |
| T5 | S8 | inline | done | `docs/ai.md`, `README.md`, `apps/fin-android/docs/design-system.md` updated; commits linked to #113 |

## Log

L1 (user, verbatim): "Mejora la parte de IA quiero que tenga acceso a toda la aplicación ya que por ejemplo le pedí que registrada mi ahorro en usdc pero me dijo que esa moneda no existe la debe poder crear 

Además mejora la vista del chat de IA permitiendo tomar fotos directamente por ejemplo si quiero tomarle foto a una factura 

En ese aspecto copiaste de aplicaciones de IA como gémini chatgpt Claude(diseño y funciones)"

L2: Issue #113 opened. Baseline `main` at `30ebc08` (v0.14.1); only `AGENTS.md` is modified in the worktree (pre-existing, not part of this feature). Root cause of the USDC complaint: no active account had USDC, the Ask system prompt forbids proposing actions without a matching account and only has account-less-invalid drafts (no account/category creation kinds), so the model answered that the currency does not exist. Ask context only includes accounts/categories/month/budgets/goals/subscriptions/forecast/recent transactions (server) and accounts/categories/month/budgets/subscriptions/goals/fx/transactions (local Android).

L3 (implementation): API Ask context and draft kinds expanded (T1/T2). Web camera capture, chat-style answer layout and account/category draft confirmation (T3). Android camera capture via FileProvider, draft confirmation and local AI parity (T4). Docs and feature log updated (T5).

L4 (verification): API `uv run pytest -q` -> 374 passed (file `test_ai_chat_actions.py` 12 passed; `test_ai_ask_tools.py` 3 passed), ruff check/format check clean, mypy clean. Web `npm run typecheck` clean, `npm run test` -> 51 files / 420 tests passed, `npm run build` ok. Android `./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` -> BUILD SUCCESSFUL, 69 suites / 538 tests / 0 failures / 0 errors / 0 skipped. Notes: web `formatMinor` falls back to `1500.00 USDC` for 4-letter currencies (Intl rejects non-ISO codes); local Android Ask has no web/Android photo thumbnails yet (filenames shown).

L5 (user, verbatim): "haz que las fotos se muestren como miniaturas   corrige lo de las monedas de mas de 4 letras \nluego de osea haz push y crea el release"

L6 (follow-up): Web `formatMinor` now formats currency codes longer than 3 characters with grouped major units and the code (`1,500.00 USDC`, `1,234,567.89 TOKEN`) instead of the broken `Intl` fallback (`1500.00 USDC`); 3-letter codes keep the existing Intl symbol formatting. Android Ask shows image thumbnails (sampled Bitmap decode from attachment base64) in composer attachment rows and user bubbles; non-image attachments keep the filename label. Tests: web 421 passed + typecheck/build; Android gate green 69 suites / 538 tests. Commits for the fixes plus release bump and tag `v0.14.2` follow the user's push/release request.

L7 (release): Fixed commits `db95e4a` (web currency formatting), `45273f3` (Android thumbnails), `fa04ad5` (docs). Release bump `05bf380` (`chore(release): bump py-core, web, desktop and Android to 0.14.2 (#113)`; Android versionCode 34 / versionName 0.14.2) pushed to `main` with tag `v0.14.2`; issue #113 closed. Release workflow run `52619818263` completed with conclusion `success` (Build Android APK, Build desktop AppImage, Build desktop Windows installer, Build py-core artifacts, Publish GitHub release all green); release published 2026-12-29T21:56:48Z with `fin-android.apk` (29,489,172 B), `Fin_0.14.2_amd64.AppImage` (83,823,096 B), `Fin_0.14.2_x64-setup.exe` (5,846,887 B), `py_core-0.14.2-py3-none-any.whl`, `py_core-0.14.2.tar.gz`, `SHA256SUMS` and `SHA256SUMS.sig`.
