# Fin Android

Android client for Fin: Kotlin + Jetpack Compose with the Señal design system,
an on-device Room ledger and WorkManager sync against the FastAPI service. It
works with no server: first run offers **Use on this device** (a local profile
with a seeded ledger) and **Connect to a server** (the existing API session).
Tokens stay encrypted on the device, the six synced entities are mirrored
locally and moves can be created, edited and deleted offline.

A local profile can connect to an empty server account later; the local outbox
is uploaded before the first bootstrap. Account and category editing beyond the
seeded rows is still server-side only; see [Limits](#limits).

## Requirements

- JDK 17 or newer (built and verified with Java 21).
- Android SDK at `ANDROID_HOME` or in `local.properties`:
  - platform `android-37.0` (compileSdk 37, Android 17)
  - build-tools `36.0.0`
- Gradle is provided by the wrapper (9.7.1); no system Gradle is needed.
- Versions: AGP 9.4.0, Kotlin 2.4.20, Compose BOM 2026.09.00, Ktor 3.6.2,
  Room 2.8.5, WorkManager 2.11.2, KSP 2.3.15. AGP 9 compiles Kotlin itself, so
  no `kotlin-android` plugin is applied; the KGP version is pinned on the root
  buildscript classpath and KSP compiles the Room schema.

## Build and test

```bash
cd apps/fin-android
./gradlew :app:assembleDebug        # APK
./gradlew :app:testDebugUnitTest    # JVM unit tests
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

## Run

```bash
# Emulator already running and visible to adb:
./gradlew :app:installDebug
adb shell am start -n com.artur282.fin/.MainActivity
```

Or install the APK directly:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### API base URL

The default is `http://10.0.2.2:8000`, which is the host machine's loopback as
seen from the Android emulator. The login screen lets you override it; the value
is stored with the session and reused for every request. To change the compiled
default for a physical device on the LAN:

```bash
./gradlew :app:assembleDebug -Pfin.apiBaseUrl=http://192.168.1.10:8000
```

Cleartext HTTP is allowed in `res/xml/network_security_config.xml` because the
development API is plain HTTP. A production build must use HTTPS and restore the
platform default policy.

## What works

- **Local profile** — first run creates a token-free profile stored in
  `EncryptedSharedPreferences`, seeds one `Cash` account and seven categories in
  one Room transaction with matching outbox creates, and never calls the API.
  Home, Reports, Moves, account detail and Settings read Room.
- **Login / connect** — `POST /v1/auth/login` (or register when the server has no
  user) with email and password. Server errors are read from the API envelope
  (`error.code`, `error.message`, `error.request_id`) and shown on screen;
  validation errors never leave the device. Connecting a local profile to an
  empty server pushes the outbox first, marks the mirror complete and then
  pulls; a push conflict stops before the bootstrap and keeps the local data.
- **Token storage** — access and refresh tokens live only in
  `EncryptedSharedPreferences` (AES-256-SIV keys, AES-256-GCM values, key from the
  Android Keystore). Tokens are never logged, never rendered and never put in UI
  state.
- **Dashboard (Home)** — in server mode, `GET /v1/accounts/balances` and
  `GET /v1/reports/monthly` with `Authorization: Bearer`; in local mode, the same
  shapes computed from Room with the server's rules. Shows the total per currency,
  income/expenses/net for the current month and the account list.
- **401 refresh** — on `401` with `code == "unauthorized"` the client calls
  `POST /v1/auth/refresh` once with the stored refresh token (serialised by a
  mutex; the server rotates the token) and replays the request. If the refresh
  fails the tokens are cleared and the login screen reports an expired session.
- **Reports** — the monthly report: income, expenses, net, top categories,
  subscriptions and the API note.
- **Moves** — the real ledger, read from Room newest first with account and
  category names, signed amounts in Señal colours and a `Pending sync` marker.
  The form creates, edits and deletes offline: each action writes the local row
  and one outbox mutation in a single transaction. Repeated offline edits coalesce
  into the open mutation instead of queueing versions that would conflict with
  themselves; deleting a still-unsent draft removes both sides.
- **Sync engine** — bootstraps when `bootstrap_done = false` (GET
  `/v1/sync/bootstrap`, replace the mirror, store `last_seq`), pushes the outbox
  in batches of at most 100 stable `mutation_id`s (POST `/v1/sync/push`), applies
  `applied` versions and stores `conflicts` with the server version/payload, then
  pulls every page (GET `/v1/sync/pull?since=&limit=`) and applies each page in a
  Room transaction. The cursor is only advanced inside that transaction, to the
  server's `next_seq`; nothing computes `last_seq + 1`. A lost push response is
  replayed with the same mutation id, so the server reports it as a duplicate
  instead of creating a second row.
- **Background sync** — `SyncWorker` (CoroutineWorker) with a connected-network
  constraint. WorkManager runs a unique 6-hour periodic job and a unique one-time
  job on login and app start, both with exponential backoff. Settings and Moves
  expose `Sync now`, the last sync time, the pending count and the conflict count.
- **Conflicts** — a banner and a dialog list entity, entity id, server version and
  reason. `Use server` replaces or drops the local row from `server_payload` and
  removes the mutation; `Retry` rebases `base_version` to the server version,
  keeps the local payload and re-enqueues. Nothing is merged automatically, and an
  unresolved update/delete keeps both the local row and its outbox entry.
- **Settings** — local profile card (profile id, base currency, connect to a
  server) or server card (email, API URL, sync status, manual sync and sign-out).
  A server sign-out revokes the device through `POST /v1/auth/logout` when
  reachable, clears the tokens and drops the local ledger; a local sign-out only
  forgets the profile and keeps the Room ledger.

## Limits

- **Room is not encrypted.** Tokens stay in `EncryptedSharedPreferences`; the
  ledger relies on the device sandbox (assumption A2 of the milestone). Clearing
  the app data removes `fin.db` with the outbox.
- **Single user per install.** A server sign-out clears the local ledger; a
  local sign-out keeps it. There is no multi-account switching.
- **Read-only mirrors.** Only transactions are editable on the device; accounts,
  categories, subscriptions, budgets and goals are synced but not edited here.
  A local profile starts with one seeded `Cash` account and seven categories;
  creating more accounts on Android is a follow-up.
- **Bounded conflict UI.** Conflicts are resolved per mutation (use server or
  retry), not merged field by field.
- **Background timing is the OS's.** WorkManager starts the 6-hour job when the
  device and the system allow it; there is no foreground service.
- In local mode, Home and Reports read Room; in server mode they read the API
  and report an unreachable API instead of falling back to the Room mirror.
- No biometric re-authentication and no app-level PIN.
- Runtime install is not exercised in this environment (no emulator/device); the
  debug APK and the full JVM test suite are the verification.
- `androidx.security:security-crypto` is deprecated upstream. The store is
  isolated behind `data/auth/TokenStore.kt`; migrating it to a Keystore-backed
  DataStore is a contained follow-up.
- No device or refresh-token management UI and no password reset. The connect
  flow can register the first user on an empty server.

## Señal

Source of truth: `design/senal/tokens.json`. Applied in `ui/theme`.

| Token | Value | Use |
| --- | --- | --- |
| paper | `#FFFFFF` | surfaces |
| ink | `#111111` | text, borders, danger button |
| signal | `#E23B2E` | single accent, expenses and negatives |
| positive | `#0A6B3D` | income and positive net |
| warning | `#B36B00` | reserved for warnings |
| lightGray | `#F4F4F4` | quiet surfaces, dividers |

- Zero corner radius, 2 dp ink borders, no shadows or tonal elevation.
- Labels uppercase at 10 sp/700/0.14em; page titles uppercase at 30 sp/900.
- Typeface: **Archivo** (SIL OFL), six static weights bundled in `res/font`.
  License: `assets/licenses/archivo-OFL.txt`.
- Bottom navigation is an ink bar with paper labels and a signal-red marker.

## Local store

`fin.db` (Room schema v1, exported to `app/schemas/`) has eight tables:

| Table | Contents |
| --- | --- |
| `accounts`, `categories`, `transactions`, `subscriptions`, `budgets`, `goals` | the six sync mirrors; ids/versions/soft deletes and the API payload fields |
| `outbox_mutations` | one pending `create`/`update`/`delete` per entity, stable `mutation_id`, `base_version`, canonical payload, conflict state |
| `sync_state` | `last_seq`, `last_sync_at`, `bootstrap_done` and the per-install client UUID |

Money is stored as Long minor units and dates as ISO-8601 strings. DAO reads are
Flows filtered by `deleted_at IS NULL`; every multi-row write (bootstrap replace,
push outcome, pull page, local seed) is a single Room transaction. Tokens and the
local profile never enter Room.

## Layout

```
app/src/main/java/com/artur282/fin/
  FinApp.kt                     application + hand-rolled container
  MainActivity.kt               edge-to-edge host
  data/SessionRepository.kt     session state, local sign-out and server wipe
  data/MovesRepository.kt       offline create/edit/delete + outbox coalescing
  data/LedgerReader.kt          read seam shared by the API and the local ledger
  data/auth/TokenStore.kt       encrypted token and local-profile storage
  data/auth/ProfileStore.kt     local profile contract
  data/local/                   local profile, seed, Room ledger, connect/upload
  data/api/                     Ktor client, DTOs, error envelope, sync endpoints
  data/db/                      Room entities, DAOs, database, payload mapping
  data/sync/                    SyncEngine, SyncStore/SyncApi contracts, worker, scheduler
  domain/                       Money and BaseUrl (pure Kotlin, unit tested)
  ui/                           theme, Señal primitives, welcome/connect and one package per tab
app/src/test/java/com/artur282/fin/
  MoneyTest.kt  BaseUrlTest.kt
  data/api/FinApiClientTest.kt  401 refresh + error envelope (MockEngine)
  data/db/LocalStoreTest.kt     Robolectric Room tests
  data/sync/SyncEngineTest.kt   bootstrap/push/conflict/pull/offline/replay fakes
  data/sync/SyncWorkerTest.kt   worker result mapping
```

## Sync protocol notes

- `bootstrap` reads and stores the server's `last_seq` with the snapshot; the
  following pull starts at that value, so a change committed after the snapshot is
  not skipped.
- `push` sends at most 100 mutations, then the engine re-reads the pending queue.
  `mutation_id` is generated once at enqueue time and never regenerated.
- `pull` loops while `has_more` is true. `next_seq` comes from the server; the
  client never increments a cursor.
- Transient network failures leave the outbox and the cursor untouched and surface
  as `Offline`; a manual sync shows it and the worker returns `Result.retry()`.
  A non-retryable failure returns `Result.failure()` with the state preserved.

## Automatic updates (GitHub releases)

On app start and from Settings > Updates, the app checks the latest public GitHub
release of `artur282/fin`. It compares `vX.Y.Z` with `BuildConfig.VERSION_NAME`,
downloads the `.apk` plus `SHA256SUMS` into `cache/updates`, verifies SHA-256 and
opens the system installer through a FileProvider. The install is never silent:
Android requires the user to allow unknown sources (`REQUEST_INSTALL_PACKAGES` /
`canRequestPackageInstalls()`).

- Over-install requires the release APK to be signed with the same key as the
  installed app. CI now builds `:app:assembleRelease` with the stable keystore
  from the `ANDROID_KEYSTORE_BASE64` (+ password/alias) secrets and verifies the
  signature with `apksigner` before publishing. The keystore lives outside the
  repository (see `docs/release-signing.md`); losing it breaks in-place updates.
- The unauthenticated GitHub API allows 60 requests/hour; a 403 is shown in
  Settings.
- The FileProvider -> installer -> unknown-sources flow has not been exercised on
  a device.
