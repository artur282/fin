# Fix Android 0.2.1 audit findings (issue #70)

Objective: fix the bugs and UX defects found in the full Android 0.2.1 functional audit on the Android 17 emulator, with regression tests and docs.
Branch: main (work units as commits). Delivery strategy: ask-on-risk. Test runner: `cd apps/fin-android && ./gradlew --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`, `connectedDebugAndroidTest` on the emulator, `make android-check`.

## Specs

- S1 SQLCipher migration. A legacy plaintext `fin.db` migrates in place on device: open the plaintext database with `OPEN_READWRITE or CREATE_IF_NECESSARY` and use parameterized `ATTACH DATABASE ? AS encrypted KEY ?` with `execSQL` so SQL errors throw and the passphrase never appears in logcat even on failure. `DatabaseEncryptionMigrationTest` passes 2/2 on the emulator.
- S2 Session-scoped ViewModels and Welcome. FinRoot gives each session branch (signed-in / local / signed-out) its own `ViewModelStoreOwner`, cleared when the branch leaves; `WelcomeViewModel` resets `starting=false` after success. After any sign-out, Welcome shows usable buttons; no notice/state leaks across sessions or modes; accounts created after `Connect -> Use server data` auto-sync.
- S3 Moves sync and mode-aware labels. `MovesViewModel` calls `onWritten` after create/update/delete so server mode auto-syncs. Local mode never shows "Pending sync" (accounts list/detail, FX card, move detail shows "Stored locally"); server mode move detail footer reads "Local mirror · syncs with your server"; delete dialog copy adapts to local mode and never-uploaded creates.
- S4 Local network permission. Manifest declares `ACCESS_LOCAL_NETWORK`; Login and Connect request it at runtime before auth when the base URL host is a local-network address; a denial shows "Local network permission is required to reach this server. Allow nearby devices for Fin in Android settings and try again."; `http://10.0.2.2:8000` works on the Android 17 emulator after granting.
- S5 Base currency. `ProfileStore.saveLogin` stores the server user's `base_currency` (LoginViewModel and ConnectRepository pass `auth.user.baseCurrency`); `clearLocalProfile` clears the stale local base currency; Settings' local BASE CURRENCY row updates immediately after "Change base currency".
- S6 Copy, validation and feedback. "categories" plural in backup summary; "1 rate"/"N rates"; "1 conflict needs a decision"; Login footer no longer says "No offline cache"; account detail uses display type labels; form errors clear on edit (moves, accounts, FX); Reports shows local validation errors inline without a Retry card; conflict dialog closes when the last conflict is resolved; backup passphrases clear after a successful export/restore; Home accounts card shows "Loading accounts" while loading.
- S7 Reports month navigation. Reports can move to the previous/next month; `monthlyReport(month, currency)` receives the selected YYYY-MM and the header/month card reflect it.
- S8 Amount previews. Move and account forms show a formatted preview of the parsed minor-unit amount (e.g. "-1250" -> "= -€12.50"); helpers are unit tested.
- S9 FX rate edit. FX rates can be edited from Settings (create/update outbox coalescing, duplicates checked excluding self); tests cover repository and view model.
- S10 Detail navigation stack. Screen details keep a back stack: closing an account opened from the Accounts list returns to the list with its filter; system back pops one level.
- S11 Wide-screen width. Main screens constrain content to a readable max width centered on wide/landscape layouts; phone portrait is unchanged.
- S12 Hardening and docs. Cleartext HTTP is permitted only in debug builds; release network config keeps platform default. README/ROADMAP mention the fixed migration test, local network permission and debug-only cleartext. CI compiles the instrumentation tests (`:app:compileDebugAndroidTestKotlin`); the connected suite runs on the local API 37 emulator.
- S13 Verification. Unit tests, `assembleDebug`, `compileDebugAndroidTestKotlin` and `connectedDebugAndroidTest` pass; emulator smoke tests cover Welcome after sign-out, local network permission to 10.0.2.2, FX edit, month navigation, back stack, base currency and backup passphrase clearing. Issue #70 closed; release if release-worthy.

## Tasks

- T1 [S1] inline - done, commit 585e1ce; DatabaseEncryptionMigrationTest 2/2 on emulator, no key in logcat
- T2 [S2, S3] inline - done, commit c6f19e8; WelcomeViewModelTest, MovesViewModelTest
- T3 [S4, S12] inline - done, commit c6f19e8 (code) + 515d533 (CI compile) + docs commit; emulator permission prompt deny/allow verified to http://10.0.2.2:8000
- T4 [S5] inline - done, commit c6f19e8; ConnectRepositoryTest asserts server base currency; Settings row refresh verified on emulator
- T5 [S6] inline - done, commit c6f19e8; BackupSummaryTest, updated ReportsViewModelTest; emulator smoke verified
- T6 [S7, S8, S9, S10, S11] inline - done, commit c6f19e8; ReportsViewModelTest month nav, FxRatesRepository/ViewModelTest edit, LabelsTest previews; emulator month nav/FX edit/preview/landscape verified
- T7 [S13] done - testDebugUnitTest (green), assembleDebug, compileDebugAndroidTestKotlin, connectedDebugAndroidTest (green on lite_phone_37 API 37); emulator smoke covered onboarding/sign-out, local network allow/deny, base currency, Reports months, FX edit, previews, wide layout; issue #70 closed; release bumped to 0.2.2

## Log

- L1 (user, verbatim): "haz una prueba de funcionamiento completo de la aplicacion android  y busca bugs y errores asi como cosas que mejorar"
- L2 (user, verbatim): "si corrige todo"
- L3: Audit found P0 SQLCipher migration failure (CREATE_IF_NECESSARY missing + passphrase logged on failure), P0 Welcome stuck STARTING, P1 ViewModel leaks across sessions/modes, P1 missing ACCESS_LOCAL_NETWORK on API 37, P2 base currency not persisted, Moves no auto-sync, plus copy/validation/UX defects. GitHub issue #70 opened.
- L4: S12 CI scope adjusted: no third-party emulator action added to CI; the workflow compiles the instrumentation sources (`:app:compileDebugAndroidTestKotlin`) and the connected suite runs on the local API 37 emulator (all 5 tests green).
- L5: Verification on emulator-5554 (lite_phone_37, API 37): unit tests 238 green; assembleDebug + compileDebugAndroidTestKotlin green; connectedDebugAndroidTest green; smoke: fresh install → Connect → local network permission prompt appears for http://10.0.2.2:8000, deny shows the typed message, allow logs in; New account defaults to server base currency (EUR); Reports Previous/Next month call `/v1/reports/monthly?month=2026-11`; FX edit updates and auto-syncs; amount preview shows "= -€12.50"; Settings base currency row refreshes immediately; local sign-out → Welcome usable again (no stuck STARTING); account detail shows no Pending sync in local mode; landscape content centered at 720dp max width.
- L6: Commits: 585e1ce (migration), c6f19e8 (session/sync/network/UX fixes), 515d533 (CI compile), docs commit; release 0.2.2 prepared per AGENTS.md (issues closed first).
