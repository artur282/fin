# fin-android-ui-roadmap

Objective: implement the approved Android UI roadmap for `apps/fin-android` (issue #108): design-system foundation, type-safe navigation with adaptive shell, More hub, screen polish, Reports/Forecast charts, accessibility, maintainability and docs without changing API, Room schema, sync, permissions or the Señal visual language. Branch: `main`. Issue: #108. Delivery: ask-on-risk. Decisions: D1 Navigation Compose 2.10.1 type-safe routes; D2 keep 5 tabs; D3 custom Compose Canvas charts (no chart dependency); D4 previews + JVM unit tests (screenshot lib deferred); D5 Señal immutable (always light, square, 2 px borders, no shadows, no Material You/Expressive); D6 design system stays in `ui/theme` + `ui/components`, split into files with package names unchanged. Test runner: `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`.

## Specs

S1. Design system foundation.
- `ui/components/Senal.kt` is split into focused files in the same package (`SenalSurfaces`, `SenalButtons`, `SenalInputs`, `SenalFeedback`, `SenalOverlays`, `SenalNavigation`, etc.) without changing public composable signatures or visual output except documented accessibility/touch improvements.
- `@Preview` composables cover the Señal primitives (page header, card, label, section title, key-value row, buttons, fields, error card, dialog, loading, empty state, money, bottom bar/rail) wrapped in `FinTheme`; preview tooling dependencies are added.
- A JVM unit test reads `design/senal/tokens.json` and asserts the Compose palette (`Color.kt`) matches every color token; missing tokens (`signalOnDark`, `warningInk`) are added to `Color.kt`.
- Core primitives carry semantics: page/section titles are headings, clickable controls expose button roles and ≥48 dp touch targets, loading/error feedback uses live regions/state descriptions where applicable.

S2. Type-safe navigation and adaptive shell.
- Navigation Compose 2.10.1 with `@Serializable` route objects covers Home, Moves, Reports, More, Settings, AccountList(filter), AccountDetail(id), MoveDetail(id) and FeatureDetail(id).
- `MainShell` uses a `NavHost`; the bottom bar shows only on top-level tab destinations and hides on details; 5 tabs remain (Home, Moves, Reports, More, Settings); detail navigation keeps hoisted `MovesViewModel`/`AccountsViewModel` behavior and pop returns to the originating screen; state survives configuration change/process death via Navigation saved state; system back pops details.
- On widths ≥ 600 dp the shell shows a Señal square-styled `NavigationRail` instead of the bottom bar; content keeps the 720 dp readable column; tab switching uses single-top state-preserving navigation.
- Pure helpers (tab↔route mapping, top-level detection, adaptive breakpoint) are unit-tested; manifest enables predictive back where applicable.

S3. More hub with search.
- `MoreScreen` shows the 11 destinations (Planning: Budgets, Goals, Subscriptions, Forecast, Plan; AI: Ask, AI providers, Receipts; Data: Imports, Framework, Categories) as scannable rows with a square monogram badge, title, one-line detail and trailing chevron; callback `onOpenFeature(id)` and all `FeatureIds` stay unchanged.
- A search field filters entries by title/detail (case-insensitive); sections without matches are hidden; a clear empty state appears when nothing matches; search state survives configuration changes.
- Pure filter logic is a separate testable function with unit tests (all 11 entries, case-insensitive match, no-match empty result, section filtering).

S4. Shared screen feedback.
- Shared Señal components/patterns for loading, skeleton/placeholder, empty, inline error and retry are defined once and adopted by Home, Moves, Reports, Settings, Ask and feature screens where applicable; error/loading/empty text uses the existing `Text` i18n path.

S5. Home polish.
- Home keeps all existing data/actions and gains a clearer hierarchy: prominent total-balance card, monthly overview with flat Income/Expenses/Net stat tiles, section headings for accounts, account rows with button semantics/chevron, and consistent loading/empty/error feedback.
- Pure presentation helpers added for Home are unit-tested; no ViewModel API break for `FinRoot`.

S6. Moves polish.
- Moves keeps every existing flow (list, create, edit, delete, transfer, sync card, conflict dialog, notices) and improves scannability: entries grouped by day with date section headers, aligned/signed amounts with income/expense color treatment, pending-sync markers retained, a fixed "New move" action, and consistent empty/loading/error presentation.
- Grouping/filter logic is a pure testable function with unit tests; screen-level accessibility semantics added to rows/actions.

S7. Reports and Forecast charts.
- New Señal chart component(s) in `ui/components/` render flat canvas charts with Señal colors (paper/ink/signal/positive/warning), no gradients or shadows, and an accessible text/description alternative.
- Reports shows a chart for available report data (e.g., income vs expenses vs net and/or top categories); Forecast shows a projection chart using the existing forecast data shape; no API/DTO/ViewModel contract changes required beyond additive read-only helpers.
- Chart scaling/geometry is a pure function with JVM unit tests.

S8. Settings split and consistency.
- `SettingsScreen.kt` (811 lines) is decomposed into section composables/files under `ui/settings/` without changing its public composable signature; sections keep all existing behavior (profile/preferences, FX, sync, updates, backup, server tools, sign out), destructive actions keep confirmation, and section headings/semantics/feedback are consistent with Señal.

S9. Ask screen polish.
- Ask keeps existing ViewModel behavior and improves the chat UX: empty-state greeting/suggestions, `imePadding`/navigation insets, auto-scroll to newest turn, disabled/blank send handling, attachment chips/remove buttons with accessible labels, draft cards with clear Confirm/Dismiss hierarchy, and consistent error/loading feedback.
- Any new pure helper is unit-tested; existing Ask tests stay green.

S10. Accessibility and feature screen consistency.
- Icon-only/image/click/expand controls have accessible labels/roles, page and section titles are headings, touch targets are ≥48 dp, progress/loading/error/charts expose state/description to TalkBack, and text scales without clipped fixed heights across the app.
- Remaining feature screens (Budgets, Goals, Subscriptions, Categories, Plan, Framework, Imports, Receipts, AI providers, Onboarding/Login/Welcome/Connect) adopt consistent section cards/headings, empty/loading/error feedback and semantics without changing their business behavior; Subscriptions orders items deterministically (e.g., upcoming/status) via a pure tested helper if data permits.

S11. Maintainability, docs and strings.
- `FeatureViewModels.kt` (1579 lines) is split into per-feature files in the same package with no behavior change; new pure helpers are separated where useful; `apps/fin-android/docs/design-system.md` documents Señal Android tokens, component catalogue, previews, navigation/adaptive shell, accessibility rules and testing expectations; `apps/fin-android/README.md` UI section records the changes.
- Every new English UI string used by `Text` has Spanish entries in `I18nDictionary`; existing dictionary fallbacks stay intact.

S12. Verification and closure.
- `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` is green; all new unit tests pass; existing tests stay green.
- No API, Room schema, sync or permission changes; local mode and server mode flows preserved. Independent verification runs for the dependency changes (high-risk item 5). `make check` does not apply (no Python/web/CLI changes; GNU Make unavailable on this Windows host). Native review CLI is unavailable (`gentle-ai 1.49.0` has no `review` subcommand). Commits are linked to #108; issue closes after verification; release decision documented in the log.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | delegated (foundation) | done | `Senal.kt` split into `SenalSurfaces/Buttons/Inputs/Feedback/Overlays/Navigation/Money.kt` + `SenalPreviews.kt` (18 previews); tooling deps in `libs.versions.toml`/`build.gradle.kts`; `SenalTokensTest.kt` (tokens↔Color.kt, 448 tests total); a11y baseline (headings, Role.Button/Tab, 48dp, live regions); agent run `:app:testDebugUnitTest :app:assembleDebug` green |
| T2 | S2 | delegated (nav) | done | Navigation Compose 2.10.1 `@Serializable` routes (`ui/navigation/AppRoutes.kt`), `NavHost` in `FinRoot.kt`, `ConnectRoute`, `SenalNavigationRail` (>=600 dp), manifest predictive back, `AppRoutesTest` (5 tests); commit `5ee6cab` |
| T3 | S3 | delegated (more) | done | `MoreEntries.kt` (11 IDs, filter), `MoreScreen.kt` monogram rows + search + empty state, `MoreEntriesTest` (7 tests); commit `42cb2c8` |
| T4 | S4, S5 | delegated (home) | done | `HomePresentation.kt` (`balanceTotals`, `monthStats`), Home flat stat tiles + account row semantics, `HomePresentationTest` (6 tests; fixed `keys`); commit `0f5feea` |
| T5 | S6 | delegated (moves) | done | `MovesPresentation.kt` (`groupMovesByDate`, `moveAmountTone`), day headers, pinned New move bar, `MovesPresentationTest` (5 tests); commit `1573fb3`; inline follow-up fixed `ChoiceField` roles/48 dp |
| T6 | S7 | delegated (reports) | done | `SenalCharts.kt` canvas signed bar chart + `SenalBarMeter`, `ReportsCharts.kt`, Reports cashflow/top-category bars, Forecast projected net chart, `SenalChartsTest` (11) + `ReportsChartsTest` (6); commit `cec5cea` |
| T7 | S8 | delegated (settings) | done | `SettingsScreen.kt` 811→195 lines split into `Settings*Section.kt`/`SettingsDialogs.kt`/`SettingsComponents.kt`/`SettingsFormat.kt`, `SettingsFormatTest`; commit `c3213c5` |
| T8 | S4, S9 | delegated (ask) | done | `AskScreen.kt` suggestions/insets/auto-scroll/attachments/draft polish, `AskUi.kt` (`canSend`/`canSubmit`/`askSuggestions`), `AskUiTest`; commit `b6c2399` |
| T9 | S10 | delegated (feature screens) | done | T9a Budgets/Goals/Subscriptions/Categories + `FeatureComponents` + `SubscriptionsPresentation`/test; T9b Plan/Framework/Imports/Receipts/AiProviders + `FeaturePolishHelpers`/`FeaturePolishTest`; commits `5c34eeb`, `04bc430` |
| T10 | S10 | delegated (onboarding/auth) | done | Onboarding/Login/Welcome/Connect semantics, keyboard/insets/live regions; `OnboardingAccessibility.kt` + test; commit `9f18212` |
| T11 | S11 | delegated (split + docs) | done | `FeatureViewModels.kt` split into 9 same-package files (`FeatureViewModelHelpers`, `Budgets/Goals/Subscriptions/Forecast/Ask/AiProviders/Receipts/ImportsViewModel`), 28 declarations preserved, commit `a0b6634`; `docs/design-system.md` + README UI section + navigation-rail preview, commits `865aac0`, `82931d1`; `ChoiceField` 48 dp/role fix, commit `96fc544` |
| T12 | S12 | inline | done | Independent verifier: 9/12 specs met initially; correction batch `2e38718`, `cb0da63`, `25546ea`, `d46a7ac`; recheck resolved S4 and S10 with no direct regressions. Gate: 68 suites, 520 tests, 0 failures, 0 errors, 0 skipped. Release decision: v0.12.0 (Android versionCode 29). Issue #108 closed. |

## Log

L1 (user, verbatim): "si arma un roadmap(solo el roadmap no implementes nada en la aplicacion sin mi autorizacion)"

L2 (user, verbatim): "procede con la implementacion las desiciones que se deben tomar escoge las mas convenientes
usa varios agentes para hacer la implementacion mas rapida"

L3: Roadmap approved for implementation. Decisions chosen: D1 Navigation Compose 2.10.1 (type-safe `@Serializable` routes; artifact already cached) instead of Navigation 3; D2 keep 5 tabs; D3 custom Compose Canvas charts (no chart dependency); D4 Compose `@Preview` catalogue + JVM unit tests, screenshot tooling deferred; D5 Señal immutable (always light, square, 2 px borders, no shadows, no Material You/Expressive/dynamic color); D6 design system remains in `ui/theme` + `ui/components`, split into files with package names unchanged to avoid broad import churn. Issue #108 opened. Baseline verified: `main` clean at `934e306` (post v0.11.0); 119 Android main Kotlin files, 56 JVM test files; Android gate runs offline with local SDK 37; `adb` not on PATH; `gentle-ai review` unavailable. Grounding findings from code: 0 `contentDescription` in `ui/**`; 0 `@Preview`; no Compose UI tests/screenshot tests; manual `DetailTarget` stack + `FinTab` (5 tabs); `MoreScreen` has 11 destinations in 3 button cards; `SettingsScreen.kt` 811 lines; `Senal.kt` 457 lines; `FeatureViewModels.kt` 1579 lines; `AskScreen.kt` 440 lines; `OnboardingScreen.kt` 431 lines; 0 Canvas/draw calls; `enableEdgeToEdge` active in `MainActivity`; `senalContentWidth` caps 720 dp. Wave plan: T1 foundation (parent + delegated) then parallel writers T2–T8 with disjoint edit surfaces, then integration gate and wave 2 (T9–T11), final gate/verifier/closure.

L4 (T1 verification): Foundation agent split `Senal.kt` into 7 component files in the same package without signature changes; added `SenalPreviews.kt` (18 previews), `compose-ui-tooling-preview`/`compose-ui-tooling` deps, `SignalOnDark`/`WarningInk`, and `SenalTokensTest.kt`. Agent ran `cd apps/fin-android && ./gradlew --offline --no-daemon :app:testDebugUnitTest :app:assembleDebug` -> BUILD SUCCESSFUL, 448 tests, 0 failures/errors/skipped. Parent spot-check of key files passed.

L5 (wave 1 integration): 10 parallel writers (nav, More, Home, Moves, Reports/Forecast, Settings, Ask, finance features, planning/data features, onboarding/auth) completed on disjoint surfaces. Parent added Spanish copy for all new strings (`Search tools`, `No matching tools`, Ask suggestions, `Monthly cashflow`, `Projected net`, month abbreviations, `No parsed framework yet`, and a `Showing first N of M rows` pattern) in `I18nDictionary.kt`/`LocalizedText.kt`; fixed `HomePresentationTest` `totals.keys`; removed a redundant `?: 0` warning in `SettingsUpdatesSection.kt`; fixed `ChoiceField` roles/48 dp in `MovesComponents.kt`. Android gate `./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` -> BUILD SUCCESSFUL, 509 tests across 67 suites, 0 failures/0 errors/0 skipped. Commits on `main`: `5ee6cab` nav, `42cb2c8` More, `cec5cea` charts, `0f5feea` Home, `1573fb3` Moves, `c3213c5` Settings, `b6c2399` Ask, `5c34eeb` finance features a11y, `04bc430` planning/data a11y, `9f18212` onboarding/auth, `2417df3` Spanish copy. Working tree clean before wave 2.

L6 (wave 2): T11a split `FeatureViewModels.kt` (1793 lines) into `FeatureViewModelHelpers.kt` plus one ViewModel file per feature in the same package; 28 top-level declarations unchanged, tests untouched (`a0b6634`). Parent fixed `ChoiceField` touch target/role (`96fc544`). T11b docs agent wrote `apps/fin-android/docs/design-system.md` and README UI section (`865aac0`), reported 17 previews (not 18) and corrected known gaps; parent added the missing navigation-rail preview and updated the guide (`82931d1`, 18 previews). Full gate after split and docs: `./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` -> BUILD SUCCESSFUL in 1m14s, 67 suites, 509 tests, 0 failures, 0 errors, 0 skipped. T12 independent verification launched due to high-risk item 5 (new Compose tooling + navigation dependencies).

L7 (T12 verification and correction batch): Independent verifier (`sed_d3f1c0d5...` scratch copy removed) confirmed gate green (67 suites / 509 tests) and S1, S2, S3, S5, S6, S7, S8, S9, S11 met; blockers: S4 (no shared skeleton/placeholder or single inline-error component), S10 (Accounts UI not swept for roles/48 dp/loading), S12 (release decision and issue closure pending). Advisories fixed: chart TalkBack summary now localizes labels/title (`25546ea`), updates progress bar exposes `progressBarRangeInfo` (`cb0da63`). Correction batch: `SenalSkeleton` + `SenalInlineError` added in `SenalFeedback.kt`, previews increased to 20, adopted in Ask/Imports/Receipts/Login/Settings/FeatureComponents and skeleton adopted in Home/Moves/Reports/Imports/Receipts (`2e38718`); Accounts list row 56 dp + `Role.Button`, loading uses `SenalLoading`, `AccountChoiceField` trigger/options 48 dp + `Role.Button` (`cb0da63`); verifier's 11 durable probes added as `VerificationProbesTest.kt` (`d46a7ac`). Full gate after corrections: BUILD SUCCESSFUL in 1m5s, 68 suites, 520 tests, 0 failures, 0 errors, 0 skipped. Recheck requested limited to S4/S10 blockers and direct regressions. Release decision: after recheck, bump all manifests/tag to v0.12.0 (Android versionCode 29) and close #108.

L8 (T12 recheck and closure): Recheck on `d46a7ac` resolved S4 (shared `SenalInlineError`/`SenalSkeleton` adopted across listed screens, 20 previews, docs updated) and S10 (accounts loading/rows/choice field semantics and 48/56 dp targets; updates progress semantics); no direct regressions. No blockers remain. #108 closed; release v0.12.0 (Android versionCode 29) follows per repo release policy.

L9 (release): Issue #108 closed on GitHub. Release bump `08b29aa` (`chore(release): bump py-core, web, desktop and Android to 0.12.0 (#108)`) updates all 14 version manifests/locks/docs (Android `versionCode = 29`, `versionName = "0.12.0"`); Android gate after bump: BUILD SUCCESSFUL, 68 suites, 520 tests, 0 failures, 0 errors, 0 skipped. Tag `v0.12.0` pushed with `main`; release workflow run `52485117965` completed successfully (py-core artifacts, Android APK, desktop AppImage, desktop Windows installer and Publish GitHub release all green).
