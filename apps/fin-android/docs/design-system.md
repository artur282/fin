# Señal Android design system

Contributor guide for UI work in `apps/fin-android`. The source of truth for
Señal is [`design/senal/tokens.json`](../../../design/senal/tokens.json); the
Android implementation lives in `app/src/main/java/com/artur282/fin/ui/theme`
and `app/src/main/java/com/artur282/fin/ui/components` (package names stay
unchanged, per decision D6).

UI work never changes the API, Room schema, sync, or permissions. Those
contracts have their own tests and review rules.

## Golden rules

- **Señal is always light.** No dark theme, no Material You, no Material
  Expressive, no dynamic color. `FinTheme` wraps a single `lightColorScheme`.
- **Square and flat.** Zero corner radius (`RectangleShape` / 0 dp shapes),
  2 dp ink borders, no shadows, no tonal elevation, no gradients. The only
  rounded exception is the navigation chrome: the floating bottom capsule
  (28 dp), its icon pills and the rail icon pills (16 dp), requested on
  2026-12-29.
- **Palette is paper, ink and one signal red** plus positive green and warning
  amber. Do not invent colors. Changing a color means updating
  `design/senal/tokens.json`, `ui/theme/Color.kt` and `SenalTokensTest`.
- **Use `Text` for visible copy.** Import
  `com.artur282.fin.ui.i18n.Text`, not `androidx.compose.material3.Text`, so
  every label, message and error goes through the English→Spanish renderer.
- **Report new English strings to the dictionary.** Add a lowercase key to
  `I18nDictionary.kt`; add a `PATTERNS` regex in `LocalizedText.kt` for text
  with runtime values.
- **Accessible by default.** ≥48 dp touch targets, headings on page and
  section titles, button/tab roles, merged clickable rows, live regions for
  loading/errors and chart descriptions.
- **Do not add fixed heights that clip at 200% font scale.** Use
  `heightIn(min = …)` for touch targets and let text wrap or scroll.
- **Keep public composable signatures.** Add parameters with defaults or new
  composables instead of breaking callers. Prefer pure helpers for logic that
  can be tested on the JVM.

## Do / Don't

| Do | Don't |
| --- | --- |
| Compose screens from `ui/components` primitives | Rebuild cards, buttons or fields inline |
| Use `SenalCard`, `SenalSectionTitle`, `SenalKeyValueRow` | Add `elevation`, `shadowElevation` or `RoundedCornerShape` outside the navigation capsule/pills |
| Import `ui.i18n.Text` for all copy | Call Material `Text` directly for user-visible strings |
| Add English strings to `ES_DICTIONARY` (lowercase key) | Leave untranslated UI copy or use uppercase keys |
| Use `Role.Button` / `Role.Tab` / `Role.Checkbox` and ≥48 dp targets | Use bare `clickable {}` rows without a role or minimum size |
| Mark page/section titles as headings | Rely on font size alone to convey hierarchy |
| Use live regions and state descriptions on feedback | Animate or swap messages silently |
| Extract pure logic into `*Presentation.kt` / `*Ui.kt` helpers | Bury testable logic inside composables |
| Keep `senalContentWidth()` on top-level screens | Stretch text across wide tablets |

## Design tokens

- `design/senal/tokens.json` — canonical Señal palette, typography, shape and
  layout values.
- `ui/theme/Color.kt` — one Compose `Color` per color token:
  `Paper #FFFFFF`, `Ink #111111`, `Muted #5F5F5F`, `Gray #8A8A8A`,
  `LightGray #F4F4F4`, `Signal #E23B2E`, `SignalDark #C7261B`,
  `SignalOnDark #FF8A7A`, `Positive #0A6B3D`, `PositiveSoft #E2F0E7`,
  `Warning #B36B00`, `WarningInk #7A4A00`, `WarningSoft #F7E9CF`.
- `ui/theme/Theme.kt` — `FinTheme` applies `SenalColorScheme`
  (`lightColorScheme` mapped to Señal colors), `SenalTypography` and
  `SenalShapes` (every corner `RoundedCornerShape(0.dp)`).
- `ui/theme/Type.kt` — Archivo (six static weights, SIL OFL) and the type
  scale: `displayLarge` 30 sp/Black page title, `headlineMedium` 14 sp/ExtraBold
  section title, `labelSmall` 10 sp/Bold uppercase label, `labelLarge`
  11 sp/Bold uppercase button, plus `SenalNumber` (18 sp/ExtraBold) and
  `SenalNumberLarge` (26 sp/Black) for money.
- `ui/components/SenalLayout.kt` — `Modifier.senalContentWidth()` keeps a
  readable 720 dp column (`widthIn(max = 720.dp)`) centered by the shell.
- `SenalTokensTest` (`app/src/test/.../ui/theme/SenalTokensTest.kt`) reads
  `design/senal/tokens.json` and asserts the palette in `Color.kt` matches
  every color token (keys and hex values).

## Motion

Señal is flat and square, never static: motion gives feedback without shadows
or rounding. Use standard Compose animation APIs (`animateColorAsState`,
`animateFloatAsState`, `AnimatedVisibility`, `animateItem`) so the system
animator duration scale (`Remove animations`) still applies. Keep durations
short (120-220 ms) and avoid scale or bounce.

- **Tabs**: `SenalBottomBar` animates the active pill color (180 ms) and the
  icon and label colors. `SenalNavigationRail` animates the pill and colors
  the same way.
- **Destinations**: `FinRoot` sets `NavHost` transitions. Top-level tabs
  cross-fade (180 ms in, 140 ms out). Detail routes (`SettingsRoute`,
  `ConnectRoute`, `AccountListRoute`, `AccountDetailRoute`, `MoveDetailRoute`,
  `FeatureDetailRoute`) slide horizontally from the end with a fade (220 ms)
  and slide back out on pop (200 ms).
- **Buttons**: `SenalButton` and `SenalMicroButton` animate the pressed
  container through `InteractionSource` (120 ms): Primary `Signal` to
  `SignalDark`, Secondary `Paper` to `LightGray`, Danger `Ink` to `Muted`,
  micro buttons `Paper` to `LightGray`. `SenalIconButton` uses the same press
  color and animates its background when it becomes enabled or disabled.
- **Feedback**: `SenalErrorCard`, `SenalInlineError` and `NoticeCard` enter
  with `SenalAppear` (fade + vertical expand, 180-220 ms); `SenalDialog` fades
  in (`SenalAppear(expand = false)`).
- **Haptics**: save and delete confirmations in `MoveFormDialog`,
  `TransferFormDialog` and `ConfirmDeleteDialog` fire
  `HapticFeedbackType.Confirm`.
- **Lists**: the Moves ledger is a `LazyColumn`; day cards use
  `Modifier.animateItem()` so a new day animates into place. Ask turns use
  `animateItem()` too, so a new question or answer slides into the thread.
- **Sheets**: move, transfer and account forms open in `SenalSheet`, a square
  `ModalBottomSheet` with an ink top rule and drag handle. It slides up from
  the bottom and can be swiped down; `ConfirmDeleteDialog`, conflicts and
  attach-file stay `SenalDialog`.
- **Charts**: `SenalSignedBarChart` bars grow from the zero baseline
  (`Animatable`, 420 ms); `SenalBarMeter` and `SenalSplitBar` animate their
  fraction from zero on first composition and animate between values on later
  changes.
- **Loading**: `SenalSkeleton` bars keep their flat light-gray plates and are
  swept by a hard-edged ink band (no gradient). The Ask pending turn uses
  `SenalTypingIndicator`, four square signal bars rising in a wave, instead of
  a spinner.
- **Paged data and disclosure**: the Reports month body switches with
  `AnimatedContent` that slides from the end for a newer `YYYY-MM` and from
  the start for an older one (fade included, 180-220 ms); the report-currency
  panel and the choice dropdowns in the move/account sheets expand with
  `AnimatedVisibility` + `expandVertically`/`fadeIn`. Ask composer attach and
  send buttons animate their background color when their enabled state
  changes.

## Motion rules for new screens

- Wrap new one-shot feedback cards in `SenalAppear`; do not animate page
  layout or continuous properties.
- Add a transition only when a route changes context (tab vs detail); do not
  add per-element entrance animations on every mount.
- Use `animateItem()` on lazy items that can be inserted or removed.
- Use `AnimatedContent` when the user pages one data set (month, period) and
  pick the slide direction from the old and new values.
- Use `SenalSheet` for forms and `SenalDialog` for short decisions.
- Keep durations between 120 and 240 ms, use linear/fast-out easing and never
  add bounce, springs or gradient sweeps; system animator scale still applies.

## Component catalogue

All components live in `com.artur282.fin.ui.components`.

| File | Composables / helpers | Notes |
| --- | --- | --- |
| `SenalSurfaces.kt` | `SenalCard`, `SenalLabel`, `SenalSectionTitle`, `SenalSectionHeader`, `SenalMonogram`, `SenalDivider`, `SenalKeyValueRow`, `SenalField` | Card is square, 2 dp ink border, 0 elevation, 16 dp padding; accepts `background` and `contentColor` (pass `Ink` + `Paper` for ink statement cards). `SenalSectionHeader` is the editorial heading: optional 8 dp `Signal` square, uppercase `heading()` title, 1 dp hairline filling the row and optional trailing label; works on paper and ink via `color`/`ruleColor`/`trailingColor`. `SenalMonogram` is the 40 dp square plate (light gray, 2 dp ink border) for rows. `SenalSectionTitle` adds `heading()` semantics. Labels are uppercased. Key-value values wrap instead of clipping. |
| `SenalButtons.kt` | `SenalButton`, `SenalMicroButton`, `SenalIconButton`, `SenalButtonVariant` (`Primary`, `Secondary`, `Danger`) | Square, 2 dp ink border, zero elevation, 48 dp minimum height. `SenalMicroButton` is 48×48 dp minimum with `Role.Button`. `SenalIconButton` is a 48 dp square glyph button (`symbol`) that takes a translated `contentDescription` as its accessible name; used by the Reports month stepper. |
| `SenalInputs.kt` | `SenalTextField` | Labelled `BasicTextField` with 2 dp ink border, placeholder, password mode, keyboard type and IME action/submit. |
| `SenalFeedback.kt` | `SenalErrorCard`, `SenalLoading`, `SenalEmptyState`, `SenalInlineError`, `SenalSkeleton` | Error card is assertive live region + `stateDescription`, optional request id and Retry. Loading and skeleton are polite live regions + `stateDescription`; skeleton renders flat light-gray plates swept by a hard-edged ink band. `SenalInlineError` is the single inline form/dialog error. |
| `SenalOverlays.kt` | `SenalDialog`, `SenalSheet` | Square 2 dp border dialog; content scrolls inside `heightIn(max = 560.dp)` with `imePadding()`. `SenalSheet` is the square `ModalBottomSheet` for forms: ink top rule, 40×4 dp drag handle, Paper container, zero radius, scrollable content up to 620 dp with `imePadding()`. |
| `SenalNavigation.kt` | `SenalPageHeader`, `SenalBottomBar`, `SenalNavigationRail` | Page header title is a heading; optional refresh/back. `SenalBottomBar` is a floating rounded Ink capsule (28 dp, Paper margin 16 dp horizontal / 8 dp vertical above the system navigation inset) with five `Role.Tab` items. Each tab is a hand-authored vector icon (`ic_nav_*` in `res/drawable`: sparkle AI, home, swap arrows Moves, bars Reports, dots More) inside a 46×28 dp rounded pill (16 dp; `Signal` with a `Paper` icon when selected, transparent with a `Gray` icon otherwise) and a one-line uppercase label `barLabel()` (0.4 sp tracking, 1.3x font-scale cap, `Movs` for Spanish Moves) kept for TalkBack and glanceability. Rail is the 96 dp paper/ink wide-layout navigation with the same icons, rounded Signal pill (56×32 dp) and label rules. |
| `SenalMotion.kt` | `SenalAppear`, `SenalTypingIndicator` | `SenalAppear` is the enter-only fade (+vertical expand) for error, inline error, notice and dialog. `SenalTypingIndicator` is the Ask pending state: four animated `Signal` square bars plus label, polite live region + `stateDescription`. |
| `SenalMoney.kt` | `SenalMoney` | Money figure with `SenalNumber` by default and explicit color override (positive/ink/signal; `SignalOnDark` on ink cards). |
| `SenalCharts.kt` | `SenalSignedBarChart`, `SenalBarMeter`, `SenalSplitBar`, `senalSignedBarGeometry`, `senalMeterFraction`, `senalSplitFraction`, `senalChartSummary`, `SenalBarSpec`, `SenalBarGeometry`, `SenalChartGeometry` | Flat Canvas charts with square bars, ink baseline, positive/negative Señal colors and one merged, localized `contentDescription` summary on the bar chart. Bars grow from the baseline and meter/split fractions animate from zero. `SenalSplitBar` is the decorative income/expense share bar (positive over signal track) whose share comes from the pure `senalSplitFraction`. Geometry and fractions are pure Kotlin. |
| `SenalLayout.kt` | `Modifier.senalContentWidth()` | Caps content at 720 dp and fills available height/width. |

Example composition:

```kotlin
SenalCard {
    SenalSectionTitle("Total balance")
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        SenalLabel("EUR")
        SenalMoney(text = "€1,250.00", style = SenalNumberLarge)
    }
    Spacer(Modifier.height(12.dp))
    SenalButton(text = "New account", onClick = { /* ... */ })
}
```

Statement surface (ink card):

```kotlin
SenalCard(background = Ink, contentColor = Paper) {
    SenalSectionHeader(
        title = "Total balance",
        color = Paper,
        ruleColor = Paper,
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        SenalLabel("EUR", color = Gray)
        SenalMoney("€1,475.50", color = Paper, style = SenalNumberLarge)
    }
}
```

On ink cards use `Paper` for primary text, `Gray` for secondary labels and
`SignalOnDark` for negative figures.

## Previews

- `ui/components/SenalPreviews.kt` is the Compose preview catalogue. Every
  preview is a private `@Preview` composable wrapped in `FinTheme` (through
  `SenalPreviewContainer` or directly for dialogs/bars) with
  `showBackground = true`; most container previews use `widthDp = 360`.
- Covered primitives: page header, card, label, section title, section header,
  monogram, key-value row, field, primary/secondary/danger/micro/icon buttons,
  text field, error card, dialog, loading, skeleton, inline error, empty state,
  money, split bar, typing indicator, ink statement card, bottom bar and
  navigation rail. `AskScreen` adds previews for the AI welcome state and the
  chat composer.
- Preview tooling dependencies are `compose-ui-tooling-preview` (implementation)
  and `compose-ui-tooling` (debug) from `gradle/libs.versions.toml`.
- To add a preview: keep it private, wrap it in `FinTheme` on a `Paper`
  surface, name it with `@Preview(name = "…", showBackground = true)`, and use
  real Señal components instead of mocks.
- Screenshot/Compose UI test tooling is intentionally deferred (decision D4);
  previews are the visual catalogue, not automated golden tests.

## Navigation and adaptive shell

Navigation uses Navigation Compose 2.10.1 with type-safe `@Serializable` routes
in `ui/navigation/AppRoutes.kt`.

| Route | Kind | Notes |
| --- | --- | --- |
| `AskRoute`, `HomeRoute`, `MovesRoute`, `ReportsRoute`, `MoreRoute` | Top-level (`data object`) | Match the 5 `FinTab` entries in order (AI first); `AskRoute` is the `NavHost` start destination. Shell chrome (bar/rail) is shown. |
| `SettingsRoute` | Detail (`data object`) | Opened from the More hub App section; Settings shows Back and hides shell chrome. |
| `AccountListRoute(filter = AccountListFilter.ALL)` | Detail (`data class`) | Filter is preserved through navigation and normalized. |
| `AccountDetailRoute(id)` | Detail (`data class`) | Back pops to the originating screen. |
| `MoveDetailRoute(id)` | Detail (`data class`) | Uses the hoisted `MovesViewModel`. |
| `FeatureDetailRoute(id)` | Detail (`data class`) | Opens a feature screen by `FeatureIds` id; More passes entry ids unchanged. |
| `ConnectRoute` | Detail (`data object`) | Opened from Settings in local profiles. |

- Pure helpers in `AppRoutes.kt`: `routeForTab(tab)`,
  `topLevelTabForRoute(route)`, `isTopLevelRoute(route)`,
  `NavDestination.topLevelTab()`, `NavDestination.isTopLevelDestination()`,
  `NAVIGATION_RAIL_MIN_WIDTH_DP = 600` and `shouldUseNavigationRail(widthDp)`.
- `ui/FinRoot.kt` hosts the `NavHost` (`startDestination = AskRoute`).
  `MainShell` shows `SenalBottomBar` only on top-level destinations and
  `SenalNavigationRail` instead on widths ≥600 dp; the phone bottom bar hides
  while the IME is visible so the fixed chat composer clears the keyboard.
  Detail destinations hide both; when the bottom bar is not shown, the content
  container pads the navigation-bar inset.
- Navigation icons are hand-authored vector drawables (`res/drawable/ic_nav_ai.xml`,
  `ic_nav_home.xml`, `ic_nav_moves.xml`, `ic_nav_reports.xml`,
  `ic_nav_more.xml`), mapped from `FinTab` in `SenalNavigation.kt`; no icon
  dependency was added.
- Tab switching uses `popUpTo(findStartDestination()) { saveState = true }` +
  `launchSingleTop = true` + `restoreState = true`. Detail navigation uses
  `navController.navigate(...)` and `onBack = { navController.popBackStack() }`.
- `MovesViewModel`, `AccountsViewModel` and `AskViewModel` are hoisted in
  `MainShell` so list/detail screens and the AI chat keep state across tab
  switches. `SessionViewModels` gives each session branch its own
  `ViewModelStore`.
- Predictive back is enabled in `AndroidManifest.xml`
  (`android:enableOnBackInvokedCallback="true"`).
- Navigation motion lives in `FinRoot.kt`: tabs cross-fade (180 ms); the six
  detail routes slide in from the end with a fade (220 ms) and slide back out
  on pop (200 ms).
- The Moves ledger (`MovesScreen`) scrolls with a `LazyColumn`: header, sync,
  notices, buttons, one day header plus one bordered day card per date
  (`Modifier.animateItem()`) and the footer are items. The pinned New move bar
  stays outside the list.
- `AppRoutesTest` covers serialization round-trips, the 5-tab mapping, detail
  routes not being top-level, and the 600 dp breakpoint.

To add a destination:

1. Add a `@Serializable` route in `AppRoutes.kt` (`data object` for a tab or a
   `data class` for parameters).
2. If it is a top-level tab, update `routeForTab`, `topLevelTabForRoute` and
   `NavDestination.topLevelTab`, and extend `AppRoutesTest`.
3. Add `composable<Route> { … }` inside the `NavHost` in `FinRoot.kt`.
4. Navigate with `navController.navigate(Route(...))`; for detail screens wire
   `onBack = { navController.popBackStack() }`. Reuse hoisted ViewModels when
   list and detail must share state.

## Screen patterns

- **More hub** (`ui/features/MoreEntries.kt`, `MoreScreen.kt`): 11 destinations
  in 4 ordered sections (Planning 5, AI 2, Data 3, App 1 — App holds Settings).
  Each section renders a `SenalSectionHeader` with the entry count outside the
  card, then a bordered card of 56 dp rows with a `SenalMonogram` plate, title,
  one-line detail and chevron. AI Ask is the top-level AI tab instead of a More
  entry. `MoreScreen` keeps a `rememberSaveable` search query, filters via pure
  `filterMoreSections(query)` (title/detail, case-insensitive, empty sections
  dropped), offers Clear and shows a `SenalEmptyState` when nothing matches.
- **Home** (`ui/home/HomePresentation.kt`, `HomeScreen.kt`): the total balance
  is an ink statement card with one row per currency (`Gray` currency label,
  `Paper` figure, `SignalOnDark` for negative). The month card uses
  `SenalSectionHeader` with the month as trailing label, the income/expense
  `SenalSplitBar` (`senalSplitFraction`) and three flat stat rows. Account rows
  carry a `SenalMonogram` from `accountMonogram`, and `New account` sits above
  side-by-side `All accounts` / `Archived` secondary buttons. Pure helpers
  `balanceTotals`, `monthStats`, `accountMonogram` and `homeFailedWithoutData`
  keep formatting and state testable.
- **Moves** (`ui/moves/MovesPresentation.kt`, `MovesScreen.kt`): day-grouped
  `LazyColumn` ledger. Each day opens with a `SenalSectionHeader` showing the
  date and the day net (`dayNetMinor`, signed in the first item's currency,
  colored by sign). Rows carry a monogram (`moveBadgeText`: `TR` for transfers,
  category initial, counterparty initial or the amount sign `+`/`-`), signed
  amounts colored by `moveAmountTone`, pending/conflict labels. Move and
  transfer forms open in `SenalSheet`, account form too; `ChoiceField`
  dropdowns expand with `AnimatedVisibility`. Sync, conflicts and transfer
  flows are unchanged.
- **Reports and Forecast** (`ui/reports/ReportsCharts.kt`, `ReportsScreen.kt`,
  `ui/features/ForecastScreen.kt`): Reports opens with a collapsed report
  currency card (`SenalSectionHeader`, active currency as trailing, `Change`
  micro button, expandable field/`Load currency`), then a month card with a
  `SenalIconButton` stepper (`‹`/`›` with accessible names), the month body in
  a directional `AnimatedContent`, a split bar and the income/expense/net
  rows. Charts and cards use `SenalSectionHeader`; the signed bar chart and
  category meters animate. Forecast renders projected-net bars plus per-month
  cards. `monthlyCashflowBars`, `categoryShareFractions`, `forecastNetBars`,
  `compactMonthLabel` and `senalSplitFraction` stay pure.
- **Settings** (`ui/settings/SettingsScreen.kt`): a ~195-line orchestrator with
  its public signature preserved. Sections live in
  `SettingsProfileSection.kt` (local profile + session),
  `SettingsPreferencesSection.kt`, `SettingsSyncSection.kt`,
  `SettingsUpdatesSection.kt`, `SettingsBackupSection.kt`,
  `SettingsAboutSection.kt`, plus `FxRatesCard.kt`, `ServerToolsSection.kt`,
  `SettingsComponents.kt`, `SettingsDialogs.kt` and pure `SettingsFormat.kt`.
  Destructive actions keep confirmation; `SettingsChoiceField` uses
  `Role.DropdownList` / `Role.RadioButton` with 48 dp options.
- **Ask** (`ui/features/AskUi.kt`, `AskScreen.kt`): AI-first chat in Señal
  skin (compact brand top bar, New chat, ink statement welcome card with
  greeting, `Try asking` section header and suggestion rows, providers
  shortcut, `LazyColumn` thread with right-aligned ink user bubbles and
  left-aligned assistant answers, fixed composer above the tab bar and
  keyboard). A pending answer shows `SenalTypingIndicator`; turns animate with
  `animateItem()`; composer camera, attach and send buttons animate their
  enabled colors. Composer offers a direct camera capture
  (`ActivityResultContracts.TakePicture` to a cache file shared with the
  system camera through `FileProvider`, downscaled to the 5 MiB limit) plus
  Image, PDF and Text/Markdown attachments; local mode injects bounded text
  facts and local transport retries transient network/429/5xx failures with
  the HTTP timeout aligned to the 120 s chat timeout. Attachment rows have
  48 dp Remove buttons, errors use `SenalInlineError`, and Draft cards keep
  Primary Confirm / Secondary Dismiss and cover account/category drafts as well
  as transactions, recurring items, goals and budgets. Pure helpers `canSend`,
  `canSubmit`, `attachmentMediaType`, `cameraPhotoFilename` and
  `cameraJpegBytes` guard blank, in-flight, MIME/extension and camera
  filename/size handling; auto-scroll follows the newest turn and pending
  answer.
- **Feature screens and onboarding**: feature screens use `SenalPageHeader`,
  section cards, headings and consistent loading/empty/error feedback without
  business-behavior changes. `SubscriptionsPresentation.kt` orders
  subscriptions deterministically (`orderSubscriptions`), and
  `FeaturePolishHelpers.kt` formats import preview rows and status labels.
  `ui/onboarding/OnboardingAccessibility.kt` exposes `onboardingProgress` and
  `choiceFieldDescription` for spoken progress and choice labels.

## Accessibility rules

- **Headings**: `SenalPageHeader` titles, `SenalSectionTitle`, and the title
  headings on Welcome/Login/Onboarding use `semantics { heading() }`.
- **Roles**: buttons use `Role.Button` (including `SenalMicroButton` and
  clickable rows), shell navigation uses `Role.Tab`, the Budgets rollover
  toggle uses `Role.Checkbox`, and Settings choices use `Role.DropdownList` /
  `Role.RadioButton`.
- **Touch targets**: `SenalButton` and `SenalMicroButton` are ≥48 dp; bottom
  bar items are ≥48 dp, rail items and the main clickable list rows (Home
  accounts, Moves, More) are ≥56 dp, and onboarding choices are ≥48 dp.
- **Clickable rows**: combine `semantics(mergeDescendants = true)` with
  `clickable(role = Role.Button)` so TalkBack reads the row as one item; hide
  decorative chevrons/monograms with `clearAndSetSemantics {}`.
- **Feedback**: `SenalErrorCard` uses an assertive live region and
  `stateDescription`; `SenalLoading` uses a polite live region and
  `stateDescription`; inline validation/errors use the shared
  `SenalInlineError` (also used by `FeatureMessage` error states).
- **Progress**: where progress is implemented, expose
  `progressBarRangeInfo` and `stateDescription` (Goals progress and the
  onboarding step indicator).
- **Charts**: `SenalSignedBarChart` merges descendants and sets a
  `contentDescription` built from the optional title plus `senalChartSummary`
  (formatted signed values), because Canvas has no semantics of its own.
- **Spoken dynamic strings**: call `translateUiText(...)` before assigning
  strings to `contentDescription` / `stateDescription` / progress descriptions
  (used in `PlanScreen`, `AiProvidersScreen` and `OnboardingScreen`).
- **Text scaling**: avoid fixed heights on text containers so 200% font scale
  does not clip; use `heightIn(min = …)`, wrapping values and scrollable
  dialogs. The bottom bar and rail cap their label font scale at 1.3x so the
  five tabs keep one-line labels instead of wrapping or overlapping.

## Internationalization

- `ui/i18n/LocalizedText.kt` defines `UiLanguage`, `translateUiText(text,
  language)` and the Compose `Text` wrapper. `UiLanguage` is set from the
  profile/preferences; `"es"` translates, `"en"` (and unknown values) stay the
  identity.
- `ui/i18n/I18nDictionary.kt` holds `ES_DICTIONARY`, an English→Spanish map
  with normalized lowercase keys (whitespace collapsed, trimmed, lowercased).
  All-uppercase source strings keep their case; trailing punctuation and
  `Label: value` prefixes are handled by `LocalizedText.kt`.
- Dynamic strings live in the `PATTERNS` regex list in `LocalizedText.kt`
  (for example `"Showing first N of M rows"` →
  `"Mostrando N de M filas"`).
- To add copy: wrap it in `ui.i18n.Text`, add the lowercase English key to
  `ES_DICTIONARY`, add a `PATTERNS` entry if values are interpolated, and
  extend `LocalizedTextTest` when the string is dynamic. Existing fallbacks
  stay intact.

## Testing and verification

Run the Android gate after UI changes:

```bash
cd apps/fin-android && ./gradlew --offline --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin
```

UI-related JVM tests (no network, no paid services):

| Test | Guards |
| --- | --- |
| `ui/theme/SenalTokensTest` | `Color.kt` palette matches every hex token in `design/senal/tokens.json` |
| `ui/FinTabTest` | Spanish bar label shortens only Moves (`Movs`), English stays `Moves` |
| `ui/navigation/AppRoutesTest` | Route serialization round-trips, 5-tab mapping, detail routes, 600 dp rail breakpoint |
| `ui/features/MoreEntriesTest` | 11 entries, 4 sections, Settings entry, monograms, case-insensitive filter, section omission, order |
| `ui/home/HomePresentationTest` | `balanceTotals` grouping/sorting, `monthStats` formatting/tones, `accountMonogram` and `homeFailedWithoutData` (error card only, no empty cards) |
| `ui/moves/MovesPresentationTest` | `groupMovesByDate` ordering, `moveAmountTone`, `dayNetMinor` and `moveBadgeText` |
| `ui/features/SubscriptionsPresentationTest` | Deterministic `orderSubscriptions` ordering and input immutability |
| `ui/features/AskUiTest` | `canSend`, `canSubmit` (attachment-only), `askSuggestions`, attachment MIME/extension resolution and new chat copy |
| `ui/components/SenalChartsTest` | Signed bar geometry, meter fraction, `senalSplitFraction` and chart summary text |
| `ui/reports/ReportsChartsTest` | Cashflow bars, category fractions, forecast bars and month labels |
| `ui/settings/SettingsFormatTest` | `formatBytes` and `updatePhaseLabel` |
| `ui/onboarding/OnboardingAccessibilityTest` | Onboarding progress labels/fractions and choice field descriptions |
| `ui/features/FeaturePolishTest` | Import preview row summaries, provider/framework labels and runway formatting |
| `ui/i18n/LocalizedTextTest` | English identity fallback, exact keys, punctuation, dynamic patterns and language normalization |

Expectations:

- Put logic that can be tested without Compose in pure functions (see
  `HomePresentation.kt`, `MovesPresentation.kt`,
  `SubscriptionsPresentation.kt`, `ReportsCharts.kt`, `AskUi.kt`) and add JVM
  unit tests for it.
- Keep existing tests green; new UI behavior needs a test or a pure helper
  test.
- Screenshot/Compose UI test tooling is intentionally deferred (decision D4):
  there are no Compose UI or screenshot tests in the Android module, and the
  instrumented test sources live under `data/db/` (Room/SQLCipher migration and
  sync error persistence) rather than Compose UI. Compose previews remain the
  visual catalogue.

## Checklist for a new screen or component

1. **Tokens** — reuse existing Señal colors and typography; only add a color
   by updating `tokens.json`, `Color.kt` and `SenalTokensTest`.
2. **Components** — build from `ui/components` primitives; put new reusable
   primitives in the owning `Senal*.kt` file without changing public
   signatures or adding elevation/rounding. Forms and creation flows use
   `SenalSheet`; short decisions use `SenalDialog`; section headings inside
   cards and page groups use `SenalSectionHeader`; list rows open with a
   `SenalMonogram`.
3. **Previews** — add a private `@Preview` in `SenalPreviews.kt` (or the
   screen file) wrapped in `FinTheme` with `showBackground = true`.
4. **Navigation** — add a `@Serializable` route in `AppRoutes.kt`; register a
   `composable<Route>` in `FinRoot.kt`; wire back navigation and update
   `AppRoutesTest` if tab/route helpers change.
5. **Screen state and feedback** — apply `senalContentWidth()`, use
   `SenalPageHeader`, `SenalLoading`, `SenalEmptyState`, `SenalErrorCard` and
   inline validation consistently; do not change ViewModel contracts.
6. **Accessibility** — headings, roles, ≥48 dp targets, merged rows, live
   regions/state descriptions, progress/chart descriptions, `translateUiText`
   for spoken strings, and no fixed heights that clip at 200% font scale.
7. **i18n** — render copy with `ui.i18n.Text`, add lowercase entries to
   `I18nDictionary.kt` and a `PATTERNS` regex for interpolated strings.
8. **Tests** — extract pure helpers, add JVM unit tests, and run the gate
   command above.
