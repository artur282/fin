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
| T2 | S2 | delegated (nav) | pending | |
| T3 | S3 | delegated (more) | pending | |
| T4 | S4, S5 | delegated (home) | pending | |
| T5 | S6 | delegated (moves) | pending | |
| T6 | S7 | delegated (reports) | pending | |
| T7 | S8 | delegated (settings) | pending | |
| T8 | S4, S9 | delegated (ask) | pending | |
| T9 | S10 | delegated (feature screens) | pending | |
| T10 | S10 | delegated (onboarding/auth) | pending | |
| T11 | S11 | delegated (split + docs) | pending | |
| T12 | S12 | inline | pending | |

## Log

L1 (user, verbatim): "si arma un roadmap(solo el roadmap no implementes nada en la aplicacion sin mi autorizacion)"

L2 (user, verbatim): "procede con la implementacion las desiciones que se deben tomar escoge las mas convenientes
usa varios agentes para hacer la implementacion mas rapida"

L3: Roadmap approved for implementation. Decisions chosen: D1 Navigation Compose 2.10.1 (type-safe `@Serializable` routes; artifact already cached) instead of Navigation 3; D2 keep 5 tabs; D3 custom Compose Canvas charts (no chart dependency); D4 Compose `@Preview` catalogue + JVM unit tests, screenshot tooling deferred; D5 Señal immutable (always light, square, 2 px borders, no shadows, no Material You/Expressive/dynamic color); D6 design system remains in `ui/theme` + `ui/components`, split into files with package names unchanged to avoid broad import churn. Issue #108 opened. Baseline verified: `main` clean at `934e306` (post v0.11.0); 119 Android main Kotlin files, 56 JVM test files; Android gate runs offline with local SDK 37; `adb` not on PATH; `gentle-ai review` unavailable. Grounding findings from code: 0 `contentDescription` in `ui/**`; 0 `@Preview`; no Compose UI tests/screenshot tests; manual `DetailTarget` stack + `FinTab` (5 tabs); `MoreScreen` has 11 destinations in 3 button cards; `SettingsScreen.kt` 811 lines; `Senal.kt` 457 lines; `FeatureViewModels.kt` 1579 lines; `AskScreen.kt` 440 lines; `OnboardingScreen.kt` 431 lines; 0 Canvas/draw calls; `enableEdgeToEdge` active in `MainActivity`; `senalContentWidth` caps 720 dp. Wave plan: T1 foundation (parent + delegated) then parallel writers T2–T8 with disjoint edit surfaces, then integration gate and wave 2 (T9–T11), final gate/verifier/closure.

L4 (T1 verification): Foundation agent split `Senal.kt` into 7 component files in the same package without signature changes; added `SenalPreviews.kt` (18 previews), `compose-ui-tooling-preview`/`compose-ui-tooling` deps, `SignalOnDark`/`WarningInk`, and `SenalTokensTest.kt`. Agent ran `cd apps/fin-android && ./gradlew --offline --no-daemon :app:testDebugUnitTest :app:assembleDebug` -> BUILD SUCCESSFUL, 448 tests, 0 failures/errors/skipped. Parent spot-check of key files passed.
