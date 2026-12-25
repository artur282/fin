# fin-currency-parity

Objective: make the default currency semantics explicit (never fixed; each expense/account can use another currency) and bring the recent onboarding, AI chat and OCR changes to Android while verifying the desktop shell stays aligned with the web build. Branch: `main`. Issue: #91. Delivery: ask-on-risk. Test runner: `make check` equivalent on Windows + `gradlew :app:testDebugUnitTest` / `assembleDebug`.

## Specs

S1. Default currency is not fixed (web + desktop + Android). UI copy in first-run onboarding, registration, Settings and local Android settings calls it **Default currency / Moneda predeterminada** and states it is only the default for reports and new accounts; accounts and each expense can use any other 3-10 character currency code. API `base_currency` naming stays for compatibility.

S2. Per-expense currency selection (web + Android). The transaction form exposes a Currency selector built from the currencies of active accounts (plus the current account when editing and the user's default currency when an account in it exists). Choosing a currency selects/keeps an account of that currency; the Account selector is filtered to that currency. The API invariant `transaction currency == account currency` stays; submission sends the selected account's currency. If no active account has a currency, the hint tells the user to create one. Helpers/ViewModel logic covered by tests.

S3. Android first-run onboarding and preferences (parity #90). `UserDto` models `preferred_language` and `onboarding_completed`; `FinApiClient` implements `PATCH /v1/me` (`preferred_language`, `base_currency`, `onboarding_completed`) and exposes profile preferences. New server users (`onboarding_completed: false`) and fresh local profiles see a full-screen Compose onboarding tour before the app shell: language (English/Español), default currency, AI provider + API key (server only, optional skip, OpenCode default `deepseek-v4.1-flash`, existing providers detected), first account (server only, optional skip, existing accounts detected), summary + finish/skip. Server preferences persist via PATCH `/v1/me`; local profiles persist completion/language in the profile store; local mode explains AI needs a server. Existing accounts/profiles (missing field or already stored) are treated as completed. Settings adds Preferences (language + default currency for server, language for local) and a "Run setup tour" entry.

S4. Android AI Ask chat parity (#89). `AIQuestionRequest` accepts `history` (max 12) and up to 4 image/PDF attachments (base64, client checks media type and 5 MiB each, question optional with attachment); `AIAnswerDto` models `proposed_actions`. Android Ask keeps a threaded conversation, sends prior answered turns as history, shows attachments/draft cards, validates/surfaces errors, and lets Confirm create the transaction or planned event/draft via the API while Dismiss stays local; duplicates are warned. New chat clears the thread.

S5. Android Receipts OCR direction parity (#89). `AIOCRDto` models `direction` (`expense` default / `income`); Receipts shows a Type selector prefilled from OCR, lets the user switch it, and saves `-abs(amount)` for expense or `+abs(amount)` for income (category suggestion uses the signed amount). Existing account/currency validation stays.

S6. Android login/registration parity (#88). Login checks `GET /v1/auth/registration-status`; when registration is open it offers a create-owner mode (email, password, default currency) calling `POST /v1/auth/register` and signs in on tokens; when closed it shows the personal-instance notice and hides registration. Errors stay typed.

S7. Desktop parity verification. The Tauri shell embeds `apps/fin-web/dist` via `beforeBuildCommand`; verify config/build path and that local/server onboarding state, language, default currency and AI settings work through shared web code; document parity matrix (web/desktop/Android) and any remaining pre-existing gaps explicitly (for example Android categories CRUD and local transfer exclusion).

S8. Tests and docs. Web tests for default-currency copy/selectors; Android JVM tests for onboarding/preferences, Ask thread/attachments/drafts, OCR direction, login registration status, and move currency selection; `docs/` and README updated; issue #91 closed, release v0.6.0 if release-worthy.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S2 (web) | inline | done | Default-currency copy in onboarding/Register/Settings/Accounts; `transactionCurrencies.ts` helper + tests; TransactionsPage currency→account selector; web 357 tests + typecheck + build green (`@623@`) |
| T2 | S3, S6 (Android onboarding/preferences/login) | inline | done | UserDto preferences, `PATCH /v1/me`, `registration-status`, `OnboardingViewModel/Screen`, `PreferencesViewModel`, Settings/local profile language + default currency + dry-run replay, Login create-owner mode; `OnboardingViewModelTest`, `LocalProfileRepositoryTest`, `FinApiClientTest`; Android 258 JVM tests green |
| T3 | S4, S5 (Android AI/OCR parity) | inline | done | AI Ask threads/history/attachments/drafts confirm/dismiss; Receipts direction Type selector; `CategoriesScreen/ViewModel`; tests in `FeatureViewModelsTest`; Android JVM tests green |
| T4 | S1, S2 (Android currency/moves) | inline | done | MoveFormState currency + account filtering (`MovesViewModel.onCurrencyChange`), AccountComponents currency hint/copy; MovesViewModelTest + Android JVM tests green |
| T5 | S7, S8 (desktop verify, tests, docs, release) | inline | done | Tauri `beforeBuildCommand` builds `fin-web`, `frontendDist` = `fin-web/dist`; shared web build/test green; docs updated; release v0.6.0 |

## Log

L1 (user, verbatim): "no hay un tipo de moneda fijo esto varia segun el gasto se puede escoger un tipo de moneda predeterminado pero nunca es un fijo

ademas verifica que todos los cambios que se realizaron coincidan en la version web,escritorio y android"

L2: Issue #91 opened. Audit confirmed: desktop wraps fin-web (shared), Android missing #90 onboarding/preferences, #89 Ask attachments/history/drafts + OCR direction, #88 registration-status UX, and per-expense currency selection is missing on web/Android. Implementing fixes across web and Android; preserving API transaction-account currency invariant.

L3 (verification): Web `npm run typecheck && npm run test && npm run build` passed (44 files / 357 tests; build OK). Android `./gradlew.bat :app:testDebugUnitTest` passed (258 tests) and `:app:assembleDebug` passed. Desktop is the Tauri shell over the same `apps/fin-web/dist` build (`apps/fin-desktop/src-tauri/tauri.conf.json`: `beforeBuildCommand` = `npm --prefix ../fin-web run build`, `frontendDist` = `../../fin-web/dist`), so release v0.6.0 picks up the shared web changes; its local/server onboarding uses the shared web routes and localStorage/native profile code verified by the web tests.

### Parity matrix
| Change | Web | Desktop (Tauri shell) | Android |
|---|---|---|---|
| Default currency is never fixed; per-expense currency selector | Yes | Yes (shared web build) | Yes (Moves currency ChoiceField + Settings copy) |
| First-run tour (language, default currency, AI key, first account) + replay | Yes | Yes (shared web + local profile localStorage) | Yes (Compose OnboardingScreen + ProfileStore/local store + PATCH /v1/me + Settings replay) |
| AI Ask chat, history, attachments, drafts Confirm/Dismiss | Yes (#89) | Yes (shared web) | Yes (threaded AskScreen/ViewModel + draft confirm via createTransaction/createPlannedEvent) |
| Receipts OCR direction expense/income | Yes (#89) | Yes (shared web) | Yes (Type selector + signed amount) |
| One-time registration status UX (#88) | Yes | Yes (shared web) | Yes (Login checks registration-status + create-owner form) |
| Categories create/rename/bucket/delete (#87) | Yes | Yes (shared web) | Yes (More → Categories server mode) |
| OpenCode provider catalog/UI | Yes (#87) | Yes (shared web) | Yes (AI providers list + onboarding default, deepseek-v4.1-flash) |
| Transaction/account edits + week budgets/FX/AI summaries/anomalies/goals metrics | Yes (#87) | Yes (shared web) | Server-side fixes shared through API; Moves edit/delete and Reports AI anomalies already existed; local goal/budget copy stays local rules |
| Pre-existing limitation | — | Local native shell features unchanged | Local mode has no linked transfers/category CRUD or transfer exclusion in Room; server mode uses API reports and categories CRUD. Documented as remaining pre-existing gap, not introduced here. |

L4: Issue #91 commits and release v0.6.0 recorded below.

L5 (release evidence): Commits on `main`: `f5f1518` web currency/default semantics, `52a1dc9` Android parity, `76f9825` docs, `83bf1ad` release bump `chore(release): bump py-core, web, desktop and Android to 0.6.0 (#91)`. Tag `v0.6.0` pushed; main CI run `51818139256` all 8 jobs success; Release workflow run `51818142661` all 5 jobs success; published assets `fin-android.apk` (versionCode 19 / 0.6.0), `Fin_0.6.0_amd64.AppImage`, `Fin_0.6.0_x64-setup.exe`, `py_core-0.6.0` wheel+sdist, `SHA256SUMS` + `SHA256SUMS.sig`. Tests at release: web 357 (44 files) + typecheck/build; API 363 + ruff/format/mypy; py-core 82 + ruff/mypy; CLI 116; Android 258 JVM + `assembleDebug` + `compileDebugAndroidTestKotlin`. Issue #91 closed with summary comment. Full local Make-check equivalent green on Windows; Android JVM/instrumented compile green; no emulator/device runtime run this session.

L6 (Android emulator QA, issue #92): Installed Android SDK emulator + API 36 google_apis x86_64 image, created AVD `fin_qa` (pixel_7), booted emulator-5554, installed debug APK and drove the UI with `adb` + `uiautomator dump`/screencaps. Verified live: welcome, full local onboarding (Español, default USDC, local AI note, starter account, finish), Settings preferences/replay tour, local Moves currency selector (EUR/USDC accounts, move saved -USDC 12.00), server registration status closed notice, create-owner mode on a fresh `fin_emu` API 8001, server onboarding (language, USDC default, opencode/deepseek defaults, API key validation, skip, first account), server login with QA user, AI Ask real OpenCode answer in Spanish (279.00 USD), and Home multi-currency/server data. Bugs found and fixed in commit `128c682`: (1) AccountCreateRequest omitted required default `type` in JSON -> first account validation failed; now explicit JsonObject + FinApiClient test; (2) local onboarding changed default to USDC while seeded Cash stayed EUR -> `LocalSeedRepository.syncStarterCurrency` updates pristine starter account + outbox payload, guarded by no transactions; tests; (3) Settings Run setup tour reused retained OnboardingViewModel (stuck at finished step 5) -> keyed ViewModel per run in FinRoot; (4) API 36 has no ACCESS_LOCAL_NETWORK permission so checkSelfPermission always denied and LAN login failed -> LocalNetwork.requiresRuntimePermission(sdkInt >= 37) + test; (5) v0.6.0 APK had versionCode 19 but versionName 0.5.0 -> fixed and released as v0.6.1 (versionCode 20). Observation left as UX follow-up: after creating an account in server mode, Home shows it after manual Refresh once sync finishes (server-mode Home reads the API); not data loss (server DB + mirror/Accounts show it). Emulator flows after fixes: local onboarding Home shows Cash USDC and total USDC; replay tour starts at step 1 and Skip returns Home; LAN login via 10.0.2.2:8000 works on API 36; account creation on server `fin_emu` succeeds and appears after Refresh.

L7 (v0.6.1 release evidence): Commits `128c682` (fixes), `e8c8d87` (docs), `1e782f3` (release bump). Tag `v0.6.1` pushed; main CI run `51826007343` completed success 8/8; Release workflow run `51826011554` completed success 5/5; published assets `fin-android.apk` (versionCode 20 / 0.6.1), `Fin_0.6.1_amd64.AppImage`, `Fin_0.6.1_x64-setup.exe`, `py_core-0.6.1` wheel+sdist, `SHA256SUMS` + `SHA256SUMS.sig`. Issue #92 closed. Emulator AVD `fin_qa` (emulator-5554) left running with the debug app installed.
