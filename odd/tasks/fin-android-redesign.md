# Fin Android redesign — Señal editorial

Objective: redesign the Fin Android UI keeping the Señal identity (square, flat, 2 dp ink borders, zero radius, no shadows, light only) and borrowing Áurea's interaction craft: statement surfaces, editorial section headers, monogram badges, bottom-sheet forms, animated charts, skeleton sweep, typing indicator, and richer composition.
Branch: `main` · Delivery: `ask-on-risk` · Test runner: `cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`

## Specs

S1. **Señal identity stays.** Palette and type tokens unchanged (`design/senal/tokens.json`); zero corner radius, 2 dp ink borders, no shadows, no gradients, light only; all visible copy via `ui.i18n.Text`; new English strings added lowercase to `ES_DICTIONARY`; public composable signatures stay compatible (new parameters defaulted or new composables); no business-logic, ViewModel contract or navigation changes.

S2. **New Señal primitives and motion.**
- `SenalSectionHeader(title, modifier, trailing, color, ruleColor)`: optional 6 dp Signal square, uppercase heading (`heading()`), 1 dp hairline filling the row, optional trailing label. Works on Paper and on Ink (custom colors).
- `SenalSheet(title, onDismiss, content)`: square `ModalBottomSheet` (zero radius, Paper container, ink border rendered around content, top drag handle 36×4 dp ink bar, scrollable content with `heightIn(max = 620.dp)` and `imePadding()`), built-in slide + swipe dismiss.
- `SenalIconButton(symbol, contentDescription, onClick, modifier, enabled)`: 48 dp square bordered glyph button (pressed color like micro buttons, `Role.Button`, description via semantics).
- `SenalSplitBar(fraction, modifier, track, meterHeight)`: flat two-tone bar (Positive fill over Signal track or parameterized colors) whose fraction animates from 0 on first composition; decorative (`clearAndSetSemantics`) when used next to labeled figures.
- `SenalTypingIndicator(text, modifier)`: three square bars of animated heights (infinite transition, respects animator scale) plus label, polite live region + `stateDescription`.
- `SenalSkeleton`: bars pulse with a flat hard-edged sweep (no gradient) driven by an infinite transition; semantics unchanged.
- `SenalSignedBarChart`: bars grow from the zero baseline on first appearance (Animatable 0→1, 420 ms); geometry stays pure.
- `SenalBarMeter`: fraction animates from 0 on first appearance.

S3. **Home.**
- Total balance is an ink statement card (Ink background, Paper text, signal/paper accents) with one row per currency; label "Total balance" stays a heading.
- "This month" card uses `SenalSectionHeader` with the month as trailing label, the three stat rows, and a flat income/expense split bar computed by `senalSplitFraction` (income share of income+expenses, 0 when both ≤ 0; defined in `SenalCharts.kt`).
- Account rows get a 40 dp LightGray/Ink monogram badge (first letter of the account name).
- Actions: `New account` primary full width; `All accounts` and `Archived` secondary side by side (weight 1 each).
- Account detail shows the local balance in an ink statement card (`SenalSectionHeader`, currency trailing, `SignalOnDark` negative) above the details card.

S4. **Moves.**
- Day headers become editorial group headers: date + hairline + day net value (pure helper `dayNetMinor(items)`, signed with currency of the first item) colored by sign.
- Move rows get a 40 dp monogram badge: "TR" for transfers, else first letter of the category name (fallback counterparty, fallback amount sign `+`/`-`), income rows use PositiveSoft, expenses LightGray (pure helper `moveBadgeText`).
- `MoveFormDialog` and `TransferFormDialog` render inside `SenalSheet` (same parameters and callbacks; title, fields, Save/Delete buttons unchanged). `AccountFormDialog` also renders inside `SenalSheet`. `ConfirmDeleteDialog` stays a `SenalDialog`. `ChoiceField` dropdowns expand with `AnimatedVisibility`.
- Move detail shows the signed amount in an ink statement card (`SignalOnDark` negative, `PositiveSoft` positive).

S5. **Reports.**
- Month card: `SenalSectionHeader("Month")` + month stepper row: `SenalIconButton("‹", "Previous month")`, big month (`SenalNumberLarge`) centered, `SenalIconButton("›", "Next month")`; enabled rules unchanged (`!loading && report != null`).
- The whole month body (stepper, split bar, stat rows) animates on month change via `AnimatedContent` keyed by `report?.month`, sliding from the end when the target `YYYY-MM` is greater than the initial one, from the start when lower, with fade (180-220 ms).
- Report currency card is collapsed by default showing header + active currency + `Change` micro button; expanding (animated) reveals description, field, validation error and `Load currency`.
- Card section titles in Reports use `SenalSectionHeader`.

S6. **Ask.**
- Welcome: an ink statement card holds the AI mark, the display title and the body copy (Paper/Gray on Ink), followed by the suggestion list and providers link.
- User turns are ink bubbles with Paper text (attachments as Gray labels).
- Pending turn shows `SenalTypingIndicator("Thinking")` instead of the spinner.
- Turn items use `Modifier.animateItem()` in the LazyColumn; composer attach/send buttons animate their background color on enabled change.

S7. **More.** Sections render `SenalSectionHeader(title, trailing = entries.size)` above the bordered card (rows only inside).

S8. **Verification & docs.** New pure helpers tested on the JVM (`monthFlowFraction`, `dayNetMinor`, `moveBadgeText`); `docs/design-system.md` updated (primitives, motion, screens); previews added for new primitives; Android gate green; AVD captures reviewed for Home/Moves/Reports/Ask/More.

S9. **Release.** Bump 14 version files to 0.14.0 (versionCode 32), tag `v0.14.0`, push, watch the Release workflow, record evidence.

## Assumptions

- A1: No palette/type token changes; dark surfaces use existing `Ink`, `Paper`, `Gray`.
- A2: No new Gradle dependencies; `ModalBottomSheet` comes from the existing Material 3 BOM.
- A3: Compose animations use standard APIs so the system animator scale applies.
- A4: No Compose UI/screenshot tests (D4); pure helpers carry the new logic tests.
- A5: Moving forms to bottom sheets does not change form state fields or validation.

## Tasks

- T1 [S1] Issue #111 and this feature document — inline — done.
- T2 [S2] Primitives + motion (SenalSurfaces, SenalOverlays, SenalButtons, SenalFeedback, SenalMotion, SenalCharts) — inline — done.
- T3 [S3] Home + account detail redesign — inline — done.
- T4 [S4] Moves + sheets + account form sheet + move detail — inline — done.
- T5 [S5] Reports redesign — inline — done.
- T6 [S6] Ask redesign — inline — done.
- T7 [S7] More redesign — inline — done.
- T8 [S8] Tests, previews, design-system docs, AVD check, gate — inline — done.
- T9 [S9] Release 0.14.0 — inline — done.
- T10 [follow-up #112] Round icon bottom navigation and rail — inline — done.

## Log

- L1 (user, verbatim): "Mejor pero rediseña la app mantenimiento el mismo estilo (puedes tomar la aplicación de audiolibro sobre como se hacen animaciones vistas transiciones etc)"
- L2: Direction chosen — keep Señal (square, flat, ink borders, light only) and borrow Áurea's composition/motion patterns adapted: ink statement cards, section headers with hairline + trailing figure, monogram badges, monotone motion (grow/fade/slide) without bounce, bottom sheets with drag handle, flat skeleton sweep, typing bars.
- L3: Issue #111 opened.
- L4: Primitives added in `ui/components`: `SenalSectionHeader`, `SenalMonogram`, `SenalIconButton`, `SenalSheet` (square ModalBottomSheet, ink top rule, 40×4 handle), `SenalSplitBar`, `SenalTypingIndicator`, `senalSplitFraction`; `SenalCard` accepts `contentColor`; skeleton sweeps with a hard-edged band; bar chart bars grow from the baseline; meters animate their fraction. Previews added in `SenalPreviews.kt`.
- L5: Screens redesigned: Home (ink total balance, month split bar, monogram accounts, side-by-side secondary buttons), Account detail (ink local balance), Moves (day header with day net, monogram rows with `+`/`-` fallback, sheets for move/transfer), Account form sheet + animated `ChoiceField`, Move detail (ink amount), Reports (collapsed currency card with `Change`, `SenalIconButton` month stepper, directional `AnimatedContent`, split bar, editorial headers), Ask (ink welcome card with eyebrow, ink user bubbles, typing bars, `animateItem`, animated composer buttons), More (counted section headers outside cards, `SenalMonogram` rows). New dictionary key `change` → `Cambiar`.
- L6: AVD `fin_qa` visual check (API 36, 1080×2400, app language es, local profile EUR with 2 moves): captured Ask welcome, Ask chat (ink bubble; expected "no AI provider is configured" error in local profile), Home, Moves (loading skeleton sweep + loaded day header and `+`/`-` plates), New move sheet, Reports (2026-12 with split bar and chart; next-month tap → 2027-01 zero state; currency card expanded with `Cerrar`), More, Move detail. Screenshots in temp `fin-android-ui/redesign-*.png` (not committed).
- L7: Gate after changes: `./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin` BUILD SUCCESSFUL; 69 suites, 535 tests, 0 failures/errors/skipped (+4 tests: `accountMonogram`, `dayNetMinor`, `moveBadgeText`, `senalSplitFraction`, plus `Change` assertion).
- L8: Docs updated: `apps/fin-android/docs/design-system.md` (motion, catalogue, screen patterns, tests) and `apps/fin-android/README.md` (Screen polish). Detail screens (AccountDetail ink balance, TransactionDetail ink amount) updated after the first gate.
- L9: Final gate after detail screens and docs: BUILD SUCCESSFUL; 69 suites, 535 tests, 0 failures/errors/skipped.
- L10: Feature commits: `12901d8` (feature doc), `0b67e36` (primitives + motion), `ccac724` (Home), `b79ad33` (Moves + sheets), `36e699d` (account form sheet + ink account balance), `08ea16e` (move detail ink card), `95051d3` (Reports), `b866c4a` (Ask), `95f1b43` (More), `f11ae4e` (docs). Issue #111 closed on GitHub after pushing main (`d5b7dae..7b27f6b`).
- L11 (release): `7b27f6b` `chore(release): bump py-core, web, desktop and Android to 0.14.0 (#111)` updates the 14 manifests/locks/docs (Android `versionCode = 32`, `versionName = "0.14.0"`). Android gate after bump: BUILD SUCCESSFUL in 1 m 21 s, 69 suites, 535 tests, 0 failures/errors/skipped. Tag `v0.14.0` pushed with `main`; release workflow run `52604844425` started.
- L12 (release result): Release workflow run `52604844425` completed successfully: Build release APK, Verify and checksum, Publish GitHub release and all jobs green (non-blocking Node 20 deprecation annotation on `softprops/action-gh-release`). GitHub release `v0.14.0` published at https://github.com/artur282/fin/releases/tag/v0.14.0 with assets `fin-android.apk`, `Fin_0.14.0_amd64.AppImage`, `Fin_0.14.0_x64-setup.exe`, `py_core-0.14.0-py3-none-any.whl`, `py_core-0.14.0.tar.gz`, `SHA256SUMS` and `SHA256SUMS.sig`.
- L13: Follow-up issue #112 (user asked to switch the bottom navigation to icons and make it non-square like other apps): `e09feda feat(android): use icon tabs in a rounded floating navigation bar (#112)` reworks `SenalBottomBar` into a floating rounded Ink capsule (28 dp, Paper margin 16×8 dp inside the navigation-bar inset) with hand-authored vector icons (`res/drawable/ic_nav_ai|home|moves|reports|more.xml`, no new dependency), a rounded Signal pill (16 dp) behind the selected icon and small uppercase labels kept for TalkBack; `SenalNavigationRail` gets the same icons and pill. Rounding is documented as the only exception to Señal square geometry in `docs/design-system.md`; README updated. AVD check (fin_qa, debug 0.14.0): screenshot `nav-ask.png` and `nav-home.png` show the capsule, icons and active pill; emulator stopped. Gate: BUILD SUCCESSFUL, 69 suites, 535 tests, 0 failures/errors/skipped. Issue #112 closed.
- L14 (release 0.14.1): bump `2eabf0e` `chore(release): bump py-core, web, desktop and Android to 0.14.1 (#112)` (Android `versionCode = 33`, `versionName = "0.14.1"`); Android gate after bump BUILD SUCCESSFUL in 1 m 13 s. Tag `v0.14.1` pushed; release workflow run `52609271391` started.
- L15 (release 0.14.1 result): Release workflow run `52609271391` completed successfully (all jobs green, non-blocking Node 20 deprecation annotation on `softprops/action-gh-release`). Release `v0.14.1` published at https://github.com/artur282/fin/releases/tag/v0.14.1 with `fin-android.apk`, `Fin_0.14.1_amd64.AppImage`, `Fin_0.14.1_x64-setup.exe`, `py_core-0.14.1-py3-none-any.whl`, `py_core-0.14.1.tar.gz`, `SHA256SUMS` and `SHA256SUMS.sig`. Docs log commit `d5dd780` (record release) followed by this release-success record commit.
