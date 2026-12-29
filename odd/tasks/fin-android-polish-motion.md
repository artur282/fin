# fin-android-polish-motion

Objective: fix the Android UI review findings (#110) and add Señal-compatible motion: i18n parity, bottom-bar fit, readable Home stats, honest error states, animated tab indicator/transitions/pressed feedback/enter animations/haptics, and a virtualized Moves ledger. Branch: `main`. Runner: `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`, plus `make check` when the DB is available. Delivery: single feature on main, work-unit commits; delivery strategy `ask-on-risk`; forecast ~350-450 authored changed lines including tests and docs.

## Specs

S1. i18n parity. In Spanish (`UiLanguage` = `es`) these render in Spanish and English stays identity: page subtitles `Monthly overview · <yyyy-MM> · <CUR>` and `Monthly report · <yyyy-MM> · <CUR>`; `New transfer` (button and dialog title); Ajustes detail `Profile, language, backup, sync, updates and server`; Welcome helper `Creates a local profile with a Cash account and starter categories. No account, no password, no network.`; onboarding header `Setup`; API key hint `Encrypted on this device and never shown again`; Reports FX help paragraph `Foreign rows convert to this currency using the latest FX rate on or before each transaction date. Leave it empty for the base currency.`; report notes `Only <CUR> transactions are included; N transactions in other currencies are excluded because v1 has no FX conversion.`, `Only <CUR> transactions are included; N transactions in other currencies are excluded because no FX rate applies.`, `Converted N transactions to <CUR> using FX rates; M transactions in other currencies are excluded because no FX rate applies.`, and `<N> transactions in other currencies excluded`; the account option in move and transfer forms shows `Efectivo · EUR` (translated parts, not the composed label). Pattern translations preserve ALL-CAPS source casing. Notice dismiss reads `Ocultar` (not `Descartar`). `LocalizedTextTest` covers every new key and pattern.

S2. Readable at every font size. Bottom bar labels never wrap; the Spanish Moves tab shows `Movs` in the bar (English `Moves`); bottom-bar and rail label font scale is capped at 1.3×; bar height uses `heightIn(min = 60.dp)`; tabs keep Role.Tab and ≥48 dp. Home "Este mes" values are never truncated (key/value rows like Reports: INGRESOS / GASTOS / NETO with signed money and tones). Home secondary buttons stack full width. Reports shows "No se detectaron anomalías" once. Home with a load error and no data shows the error card only, no empty-state cards. Verified on `fin_qa` at 100 % and 200 % font scale.

S3. Motion inside Señal. No new dependencies. Animated tab indicator (scaleX/alpha) and label colors in `SenalBottomBar`; `NavHost` fades ~180 ms by default and detail destinations slide horizontally ~220 ms (enter/exit/pop); `SenalButton` and `SenalMicroButton` animate pressed background via InteractionSource (Primary Signal to SignalDark, Secondary Paper to LightGray, Danger Ink to Muted); `SenalErrorCard`, `SenalInlineError` and `NoticeCard` enter with fade and expand; `SenalDialog` fades in; haptic feedback on save-move and delete-move confirm. Standard Compose animation APIs, so system animator duration scale (remove animations) still applies. No changes to Señal tokens, shape (0 radius, 2 dp ink borders, no shadows) or light-only theme.

S4. Ledger virtualization. MovesScreen scrolls with `LazyColumn`: day header plus one bordered day card per date (`animateItem`), header, sync, notices, buttons and footer as items; same visuals, pinned New move bar unchanged. Account detail keeps its transactions card; splitting its single card into lazy rows is a follow-up.

S5. Gates and docs. `:app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` green offline; `make check` green when the environment supports its database; `apps/fin-android/docs/design-system.md` documents the bottom-bar label rule, font-scale cap and motion. Emulator re-capture of Home, Moves and Reports at 100 % and 200 % after the change.

## Assumptions

A1. Señal shape stays square and flat; rounding, shadows and bottom-bar icons change the chosen identity and stay out of scope.
A2. The signed minor-unit amount field keeps its text input; a numeric-keypad/sign-toggle redesign is a separate product decision.
A3. The free-text ISO date field stays.
A4. The user's pre-existing `AGENTS.md` edit is not part of this feature.

## Tasks

| ID | Spec | Route | Status | Evidence |
|---|---|---|---|---|
| T1 | S1 | inline | done | `LocalizedText.kt`, `I18nDictionary.kt`, `MovesComponents.kt`; `LocalizedTextTest` green |
| T2 | S2 | inline | done | `SenalNavigation.kt`, `FinTab.kt`, `HomeScreen.kt`, `HomePresentation.kt`, `ReportsScreen.kt`; `FinTabTest`, `HomePresentationTest`, full `:app:testDebugUnitTest` green |
| T3 | S3 | inline | done | `SenalMotion.kt`, `SenalNavigation.kt`, `SenalButtons.kt`, `SenalFeedback.kt`, `SenalOverlays.kt`, `MovesComponents.kt`, `FinRoot.kt`; gate green |
| T4 | S4 | inline | done | `MovesScreen.kt` `LazyColumn` + `animateItem`; AccountDetail documented follow-up |
| T5 | S5 | inline | done | `apps/fin-android/docs/design-system.md` motion/label sections; emulator `fin_qa` re-captured Home/Moves/Reports at 100% and 200% font; Android gate green |

## Log

L1 (user, verbatim): "usa AVD liviano para ver como quedo la interfaz de la aplicación android analiza la interfaz y mira que se puede mejorar a que como la veo se ve muy basica y cuadrada sin animaciones"

L2 (user, verbatim): "si empieza"

L3: Review visit recorded in `.unslop-anything/visits/2026-12-29-1502-android-main.md`; issue #110 opened. Approved scope: fix batch plus motion within Señal.

L4 (T1): `LocalizedText.kt` adds subtitle, report-note and excluded-count patterns and applies `preserveCase` to pattern results (ALL-CAPS sources stay uppercase). `I18nDictionary.kt` adds `new transfer`, Ajustes detail, Welcome helper, Setup, API key hint, FX help paragraph keys and changes `dismiss` to `Ocultar`. Move and transfer forms translate the account name before composing `Efectivo · EUR`. `LocalizedTextTest` covers the new keys, patterns and English identity; focused run green in 42 s.

L5 (T2): `SenalBottomBar` and `SenalNavigationRail` cap the label font scale at 1.3x, keep one line (`maxLines = 1`, `softWrap = false`, `Overflow.Ellipsis`, tracking 0.6 sp) and use `heightIn(min = 60.dp)`; `barLabel()` shortens Spanish Moves to `Movs`. Home "Este mes" uses full-width `MonthStatRow` key/value rows instead of truncating tiles; Home stacks All accounts and Archived full width; Home shows the error card only when `homeFailedWithoutData` holds; Reports renders the anomaly summary once. Full `:app:testDebugUnitTest` green in 1 m 8 s.

L6 (T3): Motion inside Señal. `SenalAppear` (new `SenalMotion.kt`) gives `SenalErrorCard`, `SenalInlineError`, `NoticeCard` and `SenalDialog` a one-shot fade (+vertical expand for inline cards) using standard Compose APIs. `SenalBottomBar`/`SenalNavigationRail` animate label color, indicator scale/alpha and rail background. `SenalButton` and `SenalMicroButton` animate the pressed container (`SignalDark`, `LightGray`, `Muted`) through `InteractionSource`. `FinRoot` NavHost uses 180 ms fade for tabs and 220 ms horizontal slide + fade for the six detail routes (pop slides back out). `MoveFormDialog`, `TransferFormDialog` and `ConfirmDeleteDialog` fire `HapticFeedbackType.Confirm` on save and delete. Transfer account options also translate the account name (T1 leftover: `Efectivo · EUR`). Gate `:app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` green in 1 m 15 s after T4 edit too.

L7 (T4): `MovesScreen` scrolls with a `LazyColumn` (header, sync card, conflict banner, error/notice, New transfer, loading/empty, day header + day card with `animateItem()` and footer items; `groupMovesByDate` is remembered before the DSL). The pinned New move bar is unchanged. `AccountDetailScreen` keeps its transactions card as one item; splitting it into lazy rows is a follow-up.

L8 (T5): `apps/fin-android/docs/design-system.md` documents the Motion section (tabs, destinations, buttons, feedback, haptics, lazy items), the label/font-scale rules, the LazyColumn ledger and the new tests. Emulator `fin_qa` (debug 0.13.0 delta install): at 100% Home subtitle reads "RESUMEN MENSUAL · 2026-12 · EUR", "ESTE MES" rows show full +€1,500.00 / -€24.50 / +€1,475.50, bottom bar reads IA / INICIO / MOVS / REPORTES / MÁS in one line; Moves shows "NUEVA TRANSFERENCIA"; Reports subtitle, FX help and note are Spanish and "No se detectaron anomalías" appears once; More shows "Perfil, idioma, respaldo, sincronización, actualizaciones y servidor". At 200% font scale the bottom-bar labels stay single-line without overlap, Home values stay complete and Moves stays readable (move title wraps as before); font_scale restored to 1.0. `make check` is not available on this Windows host (no `make`); the change is Android-only and covered by the Gradle gate `BUILD SUCCESSFUL in 1m 15s`.

L9 (release): Issue #110 closed on GitHub when the docs commit landed. Release bump `81bd0f8` (`chore(release): bump py-core, web, desktop and Android to 0.13.1 (#110)`) updates all 14 version manifests/locks/docs (Android `versionCode = 31`, `versionName = "0.13.1"`); Android gate after bump: BUILD SUCCESSFUL in 1 m 17 s, 69 suites, 531 tests, 0 failures, 0 errors, 0 skipped. Tag `v0.13.1` pushed with `main`; release workflow run `52597407911` completed successfully (Android APK, py-core artifacts, desktop AppImage, desktop Windows installer and Publish GitHub release all green; assets `fin-android.apk`, `Fin_0.13.1_amd64.AppImage`, `Fin_0.13.1_x64-setup.exe`, `py_core-0.13.1` wheel/sdist, `SHA256SUMS` + `.sig`).
