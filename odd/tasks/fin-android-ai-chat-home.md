# fin-android-ai-chat-home

Objective: make AI chat the default Android main view with a Gemini-style conversational UX while preserving Señal, and restructure navigation so AI is the first/default tab and Settings moves to More. Branch: `main`. Issue: #109. Delivery: ask-on-risk. Decisions: D5 Señal immutable (white paper, ink, signal red, Archivo, 0 radius, 2 px borders, no shadows, no dark theme/Material You; Gemini inspiration is layout/interaction, not visual skin); D7 AI chat is the primary tab and start destination; D8 keep 5 tabs: AI, Home, Moves, Reports, More; Settings becomes a More entry and detail screen with Back. Test runner: `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`.

## Specs

S1. Default AI view and navigation structure.
- `AskRoute` is a top-level type-safe route and the `NavHost` start destination after onboarding/sign-in in both local and server modes; the default selected tab is AI.
- Five tabs remain in order AI, Home, Moves, Reports, More; the bottom bar/rail and adaptive ≥600 dp shell keep working.
- Settings leaves the tab bar and becomes a reachable More hub entry (new "App" section) with a detail route; `SettingsScreen` shows a Back control when opened as a detail; More keeps 11 entries total (10 planning/AI/data tools + Settings; AI Ask removed from More since it is top-level; AI providers and Receipts stay under AI) and search includes Settings.
- `AskViewModel` is hoisted at `MainShell` scope so chat turns/attachments survive tab switches; `FeatureDetailRoute(ASK)` remains a valid legacy detail route with Back.
- Route↔tab mapping, top-level detection, detail classification, More entries/filter and hoisted-state expectations are covered by JVM tests.

S2. Gemini-style chat layout (Señal skin).
- Replace the old page-header + inline composer card with a full-height chat: compact top bar with AI monogram/brand, title/subtitle (plus Back only in legacy detail and New chat when turns exist), scrollable conversation area, and a fixed bottom composer above the tab bar and keyboard.
- Empty state is centered in the conversation area with a bold greeting, short explanation, the 3 suggestion prompts, and an AI providers shortcut; tapping a suggestion sends it immediately.
- User turns are right-aligned compact bubbles/rows; assistant turns are left-aligned clean text with an AI marker and compact provider/model metadata; pending shows a thinking indicator; errors show the existing error card; context/tools/citations/aggregate metadata and draft Confirm/Dismiss cards remain below the answer.
- New chat clears the conversation (disabled while asking) and returns to the empty state; auto-scroll follows new turns and the pending answer.

S3. Composer and attachments.
- Fixed composer uses a square 2 px ink-bordered input with multiline BasicTextField, placeholder and accessible label; attach (+) button opens a Señal dialog to choose Image, PDF or Text/Markdown; send button is a 48 dp square with Role.Button and accessible Send label, enabled only when a non-blank question or attachment exists and not asking.
- Attachments (up to 4, 5 MiB) show above the input with remove controls; validation/local errors use `SenalInlineError`; a short disclaimer line appears below the composer; IME Send submits and `imePadding` keeps the composer above the keyboard without double navigation-bar padding.
- Attachments accept images (PNG/JPEG/WebP), PDF, `.txt` (`text/plain`) and `.md`/`.markdown` (`text/markdown`), including Android local mode and server mode: local mode sends decoded text files as bounded attachment facts in the Ask context; server mode validates and extracts bounded text facts in `chat_attachments.py` (UTF-8, 5 MiB / 8,000 chars cap). Existing image/PDF validation and drafts behavior stay unchanged; error copy reflects the new accepted types.

S4. Señal consistency, accessibility and copy.
- All new UI keeps Señal tokens (Paper/Ink/Signal/LightGray/Muted, 0 radius, 2 px borders, no shadows/gradients/glow, no custom Gmail-like dark theme or Material symbols).
- New controls are ≥48 dp with Role.Button/accessibility labels, headings/semantics preserved, and text scales without fixed clipped heights.
- Every new UI string has a Spanish entry in `I18nDictionary` or a `LocalizedText` pattern; existing strings remain valid.

S5. Verification and closure.
- `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` is green; new/updated JVM tests pass and existing tests stay green.
- No API, Room schema, sync, permissions or dependency changes. Related tests updated (`AppRoutesTest`, `MoreEntriesTest`, `VerificationProbesTest`, `AskUiTest` as applicable); docs (`apps/fin-android/docs/design-system.md`) updated for the AI-first shell and chat; previews added for chat states if practical.
- Commits linked to #109; issue closes after checks; release decision documented in the log.

S6. AI chat reliability (local provider errors).
- Investigate and reduce Android local-mode `Could not reach opencode.` failures when chatting: align Ktor `HttpTimeout` with `LocalAiClient`'s chat timeout instead of the shorter 60 s request timeout, retry transient transport failures/timeouts and 429/5xx responses with bounded exponential backoff (matching the server's retry policy), and keep safe messages that never leak keys or response bodies.
- Add JVM tests proving a transient network failure recovers on retry, retryable status handling stays correct, and the final network failure still maps to the safe `Could not reach <provider>.` message.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | `AskRoute` top-level/start destination; tabs AI, Home, Moves, Reports, More; `SettingsRoute` detail from More App section; hoisted `AskViewModel`; IME hides bottom bar; `AppRoutesTest`, `MoreEntriesTest`, `VerificationProbesTest` updated; commit `c665b8e` |
| T2 | S2, S3, S4 | inline | done | `AskScreen.kt` rewritten: compact Fin AI top bar/New chat, centered welcome with greeting/suggestions/providers shortcut, LazyColumn thread with user bubbles/assistant answers/drafts/citations, fixed composer with Image/PDF/Text-Markdown dialog, inline errors, disclaimer, 2 previews; `AskUi.kt` `attachmentMediaType`; `AskViewModel` accepts text/markdown; `LocalAiRepository` validates text attachments and injects bounded facts; Spanish dictionary entries; tests updated; commit `8d6f25e` |
| T3 | S4 | inline | done | New copy translated in `I18nDictionary.kt`; docs `apps/fin-android/docs/design-system.md` and `README.md` updated for AI-first shell, chat and attachments; no Señal token/shape/shadow changes |
| T4 | S5 | inline | done | Android gate: 68 suites / 527 tests / 0 failures / 0 errors / 0 skipped; API `tests/test_ai_chat_actions.py` 10 passed; ruff check/format and mypy clean; docs commit follows |
| T5 | S3, S6 | inline | done | Local text/Markdown facts + server `chat_attachments.py`/schema support (commit `cff8cd5`); local AI retries transient IO/timeouts/429/5xx with aligned 120 s HTTP timeout (commit `ce1ffba`); tests in `AskUiTest`, `FeatureViewModelsTest`, `LocalAiRepositoryTest`, `LocalAiClientTest`, `test_ai_chat_actions.py` |

## Log

L1 (user, verbatim): "Mejora la navegación y también la parte de chat de pregunta a la ia que sea tipo el chat de gemeni y este parte del chat de IA es la parte principal de la aplicación (vista por defecto) ya que la aplicación se centra en la IA para llevar las finanzas"

L2: User attached a Gemini empty-chat screenshot (dark background, centered greeting "¿Por dónde empezamos?" and bottom pill composer with +, input, mic and send). Issue #109 opened. Decisions D7 AI chat is the start destination/first tab; D8 five tabs AI/Home/Moves/Reports/More with Settings moved into More as a detail route; D5 Señal stays immutable light/square/no-shadow (Gemini layout and interaction only, not dark skin). Baseline `main` clean at `461977f` (v0.12.0). Existing Ask works in local and server modes through `FeatureApi.aiAsk`; AskViewModel currently scoped to FeatureDetail; FinRoot start is HomeRoute; FinTab has HOME/MOVES/REPORTS/MORE/SETTINGS; More has 11 entries including ASK; SettingsScreen has no Back.

L3 (user, verbatim): "Cuando chateo con la ia a veces me responde pero la mayoría de veces me da error también solo me permite adjuntar imágenes y PDF no me deja adjuntar txt o md"

L4: New scope added to T5/S6 and S3: fix intermittent local-mode Ask errors `Could not reach opencode.` (root causes found: Ktor `HttpTimeout.requestTimeoutMillis` capped requests at 60 s while `LocalAiClient` expects 120 s, and Android local transport had no retries unlike the server's `HttpProvider` retry policy) and accept `.txt`/`.md` attachments in Android local mode and server API (`text/plain`, `text/markdown`).

L5 (implementation): Navigation restructured in `c665b8e` (AI first/start tab, 5 tabs, Settings detail from More, hoisted AskViewModel, IME hides tab bar, tests updated). Gemini-style Señal chat + local text/Markdown attachment facts in `8d6f25e` (`AskScreen.kt`, `AskUi.kt`, `AskViewModel.kt`, `LocalAiRepository.kt`, dictionary, tests, previews). Local AI retry/timeout fix in `ce1ffba` (`LocalAiClient` retries IO/timeouts/429/5xx with 250/500 ms backoff; `FinApp` HTTP request/socket timeout set to 120 s; tests for recovery and retry limit). Server accepts text/markdown attachments with UTF-8 decode, 5 MiB/8,000-char bounds and empty/invalid errors in `cff8cd5` (schemas, `chat_attachments.py`, API tests).

L6 (verification): Android gate `./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` -> BUILD SUCCESSFUL, 68 suites, 527 tests, 0 failures, 0 errors, 0 skipped. API `tests/test_ai_chat_actions.py` (Kiri PostgreSQL `fin-test-db`) -> 10 passed; standalone `prepare_chat_attachments` text checks OK; API ruff check/format and mypy clean. Release decision: close #109 and bump to v0.13.0 (Android versionCode 30) after docs commit.

L7 (release): Issue #109 closed on GitHub. Release bump `755e31b` (`chore(release): bump py-core, web, desktop and Android to 0.13.0 (#109)`) updates all 14 version manifests/locks/docs (Android `versionCode = 30`, `versionName = "0.13.0"`); Android gate after bump: BUILD SUCCESSFUL, 68 suites, 527 tests, 0 failures, 0 errors, 0 skipped. Tag `v0.13.0` pushed with `main`; release workflow run `52490712978` completed successfully (Android APK, py-core artifacts, desktop AppImage, desktop Windows installer and Publish GitHub release all green).
