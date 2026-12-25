# fin-ui-localization

Objective: localize the complete user interface in English (default) and Spanish when `preferred_language` is `es`, across web, desktop (shared Tauri web build) and Android. Branch: `main`. Issue: #93. Delivery: ask-on-risk. Test runners: web `npm run typecheck && npm run test && npm run build`; Android `gradlew :app:testDebugUnitTest :app:assembleDebug`; API/py-core/CLI unchanged but final checks green.

## Specs

S1. Language source. Web uses `preferredLanguageFor(user, mode)` (server `user.preferred_language`, local profile onboarding state) so the chosen language applies immediately after onboarding/Settings changes. Public auth pages default to English unless a stored local preference exists. Android uses the session/local profile preference (`ProfileStore.preferredLanguage()` or `LocalProfile.preferredLanguage`) and updates immediately when onboarding/Settings changes language.

S2. Web/desktop Spanish UI. A central translation layer translates exact English UI text and dynamic patterns/plurals to natural neutral Spanish, covering the app shell/navigation, public auth pages, dashboard, accounts, categories, transactions, receipts, subscriptions, budgets, goals, plan, framework, reports, forecast, imports, conflicts, Ask, AI settings, Settings, errors/notices and dialogs. It updates `<html lang>` and translates placeholder/title/aria-label attributes; user-entered ledger data (table cells, descriptions, amounts) is preserved. Onboarding continues using its existing bilingual copy and all onboarding controls match the selected language.

S3. Android Spanish UI. Compose `Text` rendering passes through the same runtime dictionary/patterns so all screens, dialogs, buttons, labels, hints, placeholders, empty states, error cards, onboarding screens, Settings, Moves, Reports, More features and login/registration flows render in Spanish when the active language is Spanish. Language selection in onboarding switches the tour immediately; saving preferences updates the rest of the app; replaying the tour starts fresh.

S4. English default preserved. With language `en` (or missing/unknown), every existing web and Android test and message remains unchanged.

S5. Tests and docs. New web tests cover Spanish exact/pattern translation, DOM application and preserving user data; new Android tests cover translation helper/patterns/English fallback. Update README/docs and parity matrix, close issue #93, run all checks, commit slices on `main`, release v0.7.0.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1, S2, S4 (web i18n layer + dictionary/patterns + DOM application + tests) | inline | done | `src/lib/i18n.ts` + generated `i18nDictionary.ts` (1438 entries + patterns), `LocalizeDom`/`setUILanguage`/`t`; App integration with stored language + route remount; Dashboard/Transactions/Goals/Reports/Forecast/Subscriptions dynamic messages via `t`; `src/lib/i18n.test.tsx`; 361 tests pass, typecheck + build green |
| T2 | S1, S3, S4 (Android i18n wrapper + dictionary/patterns + language wiring + tests) | inline | done | `ui/i18n/LocalizedText.kt` + generated `I18nDictionary.kt`; all material3 Text imports replaced by localized Text wrapper; FinRoot/Onboarding language state wiring; `LocalizedTextTest`; Android JVM tests + assembleDebug green |
| T3 | S2/S3 coverage audit, docs, release | inline | done | Coverage audit 610+/682 web candidates and 758+/824 Android candidates (remainder code/brand/partial fragments; dynamic patterns covered); README, docs/ai.md, Android README updated; all checks green; release v0.7.0 |

## Log

L1 (user, verbatim): "si localiza la interfaz"

L2: Issue #93 opened. Plan: central English->Spanish dictionary + dynamic regex patterns shared by web runtime and Android Compose Text wrapper; English is identity/default. Web applies translations through a DOM localization boundary tied to auth language and remounts on switch; Android passes all material3 Text imports through the localized wrapper and tracks active language with Compose state.

L3 (verification): Web `npm run typecheck && npm run test && npm run build` passed (45 files / 361 tests). Android `./gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin` passed. Coverage audit: dictionary has 1438 entries plus plural/label patterns; remaining extracted strings are code fragments, model/brand names or already-Spanish onboarding copy. English defaults preserved in all existing tests; new tests cover Spanish exact/pattern/DOM translation and user-data preservation (web) and helper normalization/patterns (Android).

L4 (release evidence): Commits on `main`: `c7a3ed9` web localization, `3b6d45b` Android localization, `577fa84` docs, `3a20ff9` release bump to 0.7.0 (Android versionCode 21). Issue #93 closed. Tag `v0.7.0` pushed; main CI run `51829359528` 8/8 jobs success; Release workflow run `51829362242` 5/5 jobs success; assets `fin-android.apk` (versionCode 21 / 0.7.0), `Fin_0.7.0_amd64.AppImage`, `Fin_0.7.0_x64-setup.exe`, `py_core-0.7.0` wheel+sdist, `SHA256SUMS` + `SHA256SUMS.sig`. Note: server/API error messages produced only by the backend remain English unless they match the client dictionary; all client-owned labels, buttons, titles, hints, placeholders, dialogs, menus, onboarding, errors and dynamic counts are localized.
