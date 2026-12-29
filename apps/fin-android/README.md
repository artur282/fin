# Fin Android

Android client for Fin: Kotlin + Jetpack Compose with the Señal design system,
an on-device Room ledger and WorkManager sync against the FastAPI service. It
works with no server: first run offers **Use on this device** (a local profile
with a seeded ledger) and **Connect to a server** (the existing API session).
Tokens and the on-device ledger stay encrypted on the device, the seven
synced entities (including FX rates) are mirrored locally and moves can be created, edited and deleted offline.

A local profile can connect to an empty server account later; the local outbox
is uploaded before the first bootstrap. It can also export its ledger to a
versioned JSON file and restore it on the same device or on the desktop; see
[Backup and restore](#backup-and-restore). Accounts can be created, edited,
archived and unarchived on the device. The **More** tab opens
Budgets, Goals (savings plans), Subscriptions, Forecast, AI Ask (chat thread
with history, image/PDF attachments and draft Confirm/Dismiss), AI providers,
Receipts (OCR with expense/income direction), Imports, Plan, Framework and
Categories (create, rename, bucket, delete) in both server and local profiles;
Reports adds the AI monthly summary and anomalies cards in both modes. A local
profile computes budgets, suggestions, goals, forecast, subscription detection,
CSV imports, the planning framework, receipt OCR, AI summaries/anomalies and
Ask directly on the device with the user's own provider key; nothing asks to
connect a server. First run shows an onboarding tour for language, default
currency, AI provider/API key (stored on the device for local profiles) and
first account; Settings edits the same preferences and can replay the tour.
See [Limits](#limits) for the remaining server-only items. The default
currency is only a default: Moves lets each expense pick a currency among the
accounts that hold it. Preferred language `es` localizes the Compose interface
(buttons, titles, dialogs, fields, hints, errors and onboarding) through a
central English→Spanish dictionary and pattern renderer; English remains the
default.

## Requirements

- JDK 17 or newer (built and verified with Java 21).
- Android SDK at `ANDROID_HOME` or in `local.properties`:
  - platform `android-37.0` (compileSdk 37, Android 17)
  - build-tools `36.0.0`
- Gradle is provided by the wrapper (9.7.1); no system Gradle is needed.
- Versions: AGP 9.4.0, Kotlin 2.4.20, Compose BOM 2026.09.00, Ktor 3.6.2,
  Room 2.8.5, SQLCipher 4.21.0 (`net.zetetic:sqlcipher-android`), WorkManager
  2.11.2, KSP 2.3.15. AGP 9 compiles Kotlin itself, so
  no `kotlin-android` plugin is applied; the KGP version is pinned on the root
  buildscript classpath and KSP compiles the Room schema.

## Build and test

```bash
cd apps/fin-android
./gradlew :app:assembleDebug        # APK
./gradlew :app:testDebugUnitTest    # JVM unit tests
./gradlew :app:compileDebugAndroidTestKotlin  # instrumented test compile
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

Debug builds default to `http://10.0.2.2:8000`, the host machine's loopback as
seen from the Android emulator. Release builds permit HTTPS only, so their
default is empty and the login screen requires an explicit `https://` URL. The
login screen lets you override it; the value is stored with the session and
reused for every request. To change the compiled default:

```bash
./gradlew :app:assembleDebug -Pfin.apiBaseUrl=http://192.168.1.10:8000
./gradlew :app:assembleRelease -Pfin.apiBaseUrl=https://fin.example.com
```

Cleartext HTTP is allowed only by the debug override
(`src/debug/res/xml/network_security_config.xml`) because the development API is
plain HTTP; the main/release config in `res/xml/network_security_config.xml`
rejects cleartext.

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
  subscriptions, the API note, a currency selector (blank uses the base currency)
  and FX conversion metadata (converted/excluded counts and applied rates). In
  local mode foreign rows convert with the latest rate on or before each
  transaction date, direct pair then reciprocal, using integer-only half-away
  rounding like the API.
- **Plan and Framework (#82/#83, local since #106)** — Plan manages allocation settings, plan vs real, planned events (create/settle/post/delete), reminders (complete/delete) and investments (add/delete + totals) plus the allocation/pocket summary, runway and projection; Framework accepts a .md/.txt file or pasted text, previews the parsed draft and warnings, and applies the sections you choose (accounts, categories, goal/milestones, planned events, investments, reminders and the FX conversion rate). Currency fields accept 3-10 uppercase alphanumeric codes (USDC, USDT, BTC). In local mode the deterministic parser, formulas and Room-backed stores run on the device; the optional AI framework draft uses the configured local provider.
- **More (server and local profiles, #81/#106/#107)** — Budgets shows the
  current month's status with alert colours (weekly/monthly/quarterly/yearly),
  create/edit/delete and suggestions; Goals shows capped progress, the linked
  balance, priority and required monthly/months left plus per-goal milestones
  (create, delete, reached when the linked balance passes the target);
  Subscriptions adds, edits (with expense/income direction), detects and
  confirms/ignores/cancels/deletes; Forecast loads 3/6/12-month projections
  with renewals; AI Ask answers with citations and confirms/discards
  transaction, recurring item, goal and budget drafts; AI providers adds,
  tests and removes providers without echoing the key; Receipts runs OCR and
  creates the transaction; Imports infers the CSV **or PDF** mapping, previews
  rows and commits (text-table PDFs are extracted with pdfbox-android; scanned
  PDFs fall back to at most 10 rendered pages through the configured vision
  provider, with typed encrypted/invalid/no-vision errors and a 10 MiB cap).
  Categories manages rules learned from manual corrections and runs single/bulk
  AI categorization (rule confidence 95 when the kind matches the sign, then
  counterparty history, name match and the optional provider). In local mode
  the provider key is stored only in Android Keystore-backed
  `EncryptedSharedPreferences` (`fin_secure_ai_keys`), Room holds the provider
  metadata and all formulas run on the device. Reports adds the AI summary and
  anomalies cards in both modes.
- **Transfers (#107)** — Moves adds **New transfer**: same-currency or
  cross-currency between two accounts (optional target amount; otherwise the
  stored FX rate on the date applies), creating two linked `source=transfer`
  rows with a shared `transfer_id` and no category. The list shows a TRANSFER
  badge; deleting a transfer removes both legs (server `POST/DELETE
  /v1/transfers`; local Room writes and soft-deletes whose legs are excluded
  from reports, budgets, forecast, anomalies and summaries). Transfer rows are
  not editable individually; the detail shows the link and deletes the pair.
- **Server tools and auth (#107)** — In server profiles Settings adds
  **Server data** export (`GET /v1/export` saved as `fin-export-YYYY-MM-DD.json`
  via the system file picker) and **Devices** (list sessions, revoke one, or
  revoke the current device which signs out). The login screen adds **Forgot
  password?**: request a reset email with the generic server message and reset
  with a token + new password (8..128 chars), clearing tokens and returning to
  sign-in on success. Local profiles keep the local backup card instead.
- **Connect-time device-local upload (#107)** — Connecting a local profile to an
  empty server uploads the seven-entity outbox first and then transfers,
  non-default planning settings, planned events, reminders, investments, goal
  milestones and AI providers (metadata plus their saved keys via the existing
  provider endpoint), marking each row so a failed/aborted connect resumes
  safely without duplicate uploads. After success the uploaded device-local
  tables and AI keys are cleared; framework documents and import preview
  history remain device-local.
- **Accounts** — Home lists active balances with **New account**, **All
  accounts** and **Archived** entries. The accounts list filters All / Active /
  Archived and opens the account detail, which has **Edit account** and
  **Archive account** / **Unarchive account**. Writes update the Room mirror
  and one coalesced outbox mutation in a transaction with the API validation
  (name 1..120, type enum, three-letter currency, institution at most 120, int64
  opening balance) and reject a currency change while the account has live
  transactions. A pending create carries the full create schema including
  `archived` (true only for a restored archived account); archiving an unsynced
  account queues a follow-up `update` (`{"archived": true}`) based on version
  1; a synced account merges edits and the `archived` flag into one update.
  Local mode updates Room immediately; server mode queues the mutation and
  triggers a sync.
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
- **Settings** — local profile card (profile id, preferred language, default
  currency, change default currency, change preferred language, run setup tour,
  connect to a server) or server card (email, API URL, Preferences with
  preferred language + default currency saved through `PATCH /v1/me`, run setup
  tour, sync status, manual sync and sign-out). Default currency is not fixed:
  each account or expense can use another currency.
  Both profiles get an **FX rates** card listing the Room mirror with add/delete:
  the form parses an exact decimal (up to 6 places) into integer micros and
  validates the date, currency pair and duplicate pair/date. Writes queue outbox
  mutations for sync. A server sign-out revokes the device through
  `POST /v1/auth/logout` when reachable, clears the tokens and drops the local
  ledger; a local sign-out only forgets the profile and keeps the Room ledger.
- **Backup** — a local profile gets a **Backup** card with optional export and
  restore passphrase fields, **Export backup** (system `CreateDocument` picker,
  `fin-backup-YYYY-MM-DD.json`) and **Restore backup** (`OpenDocument` picker,
  10 MiB cap, counts preview and a destructive confirmation). Without a
  passphrase the file is plaintext v1; with one it is the portable encrypted v2
  envelope. See [Backup and restore](#backup-and-restore).

### UI and design system

- **Señal implementation** — tokens are sourced from `design/senal/tokens.json`
  and applied in `ui/theme` (`Color.kt`, `Type.kt`, `Theme.kt`): always light,
  square (0 radius, except the rounded floating navigation capsule and its
  icon pills), 2 dp ink borders, no shadows and no Material You or dynamic
  color. `ui/components` holds the primitives split by purpose
  (surfaces, buttons, inputs, feedback, overlays, navigation, motion, money,
  charts and layout), with `FinTheme` previews in `SenalPreviews.kt`. See
  [docs/design-system.md](docs/design-system.md).
- **Icon navigation** — the bottom bar is a floating rounded Ink capsule with
  hand-authored vector icons for AI (sparkle), Home, Moves (swap arrows),
  Reports (bars) and More (dots); the active tab sits on a rounded Signal
  pill, and the small label stays under each icon. The wide-layout rail uses
  the same icons and pill.
- **AI-first adaptive navigation** — Navigation Compose 2.10.1 type-safe
  `@Serializable` routes in `ui/navigation/AppRoutes.kt` cover the 5 top-level
  tabs (AI, Home, Moves, Reports, More) plus account, move, feature, Settings
  and connect destinations. The AI chat is the start destination; Settings
  lives in the More hub App section as a detail screen with Back. `FinRoot`
  hosts the `NavHost`, hides the bottom bar on details (and while the IME is
  visible), swaps it for `SenalNavigationRail` at ≥600 dp, keeps the 720 dp
  readable column and shares hoisted `MovesViewModel`/`AccountsViewModel`/
  `AskViewModel` instances across tabs and details.
- **Screen polish** — an editorial Señal layout: ink statement cards (Home
  total balance, account balance, move amount, Ask welcome), `SenalSectionHeader`
  headings with a hairline and trailing figure, square monogram plates,
  square `SenalSheet` bottom sheets for move/transfer/account forms, animated
  bar charts/meters, a flat hard-edged skeleton sweep and typing bars. Home
  adds an income/expense split bar and monogram account rows; Moves groups
  entries by day with day-net headers and monogram rows plus a pinned **New
  move** action; Reports has a month stepper with directional month
  transitions, a collapsed report-currency card (`Change`) and accessible
  chart summaries; Ask opens with an ink welcome, ink user bubbles, animated
  typing bars and Confirm/Dismiss draft cards; More is a searchable hub of 11
  destinations in 4 sections with counted section headers and monogram rows;
  Settings is split into section files under `ui/settings/`.
- **Accessibility** — headings on page/section titles, button/tab/checkbox
  roles, ≥48 dp targets, merged clickable rows, live regions and state
  descriptions on loading/errors/validation, progress semantics where
  implemented, chart `contentDescription` summaries and `translateUiText` for
  spoken strings; text wraps instead of clipping at 200% font scale.
- **Tests and gaps** — JVM unit tests cover tokens, routes, More filtering,
  Home/Moves/Subscriptions presentation, charts, Ask helpers, Settings
  formatting, onboarding accessibility and i18n (`LocalizedTextTest`). Compose
  previews live in `SenalPreviews.kt`; screenshot/Compose UI test tooling is
  intentionally deferred (D4).

## Backup and restore

A local profile exports its ledger to a UTF-8 JSON document and restores it
without a server (ADR 0008). The file is portable: the desktop app restores the
same document.

```json
{
  "app": "fin",
  "kind": "fin-local-backup",
  "schema_version": 1,
  "exported_at": "2026-12-14T10:00:00Z",
  "app_version": "0.14.0",
  "profile": { "profile_id": "<uuid>", "base_currency": "EUR" },
  "accounts": [], "categories": [], "transactions": [],
  "subscriptions": [], "budgets": [], "goals": [], "fx_rates": []
}
```

`fx_rates` is optional when restoring: older backups without the key restore
with no FX rates; when present it is validated (currencies, distinct pair,
positive micros, date, duplicate pair/date) and restore queues one create per
rate in the outbox.

With a passphrase, export writes the portable v2 encrypted envelope instead:

```json
{
  "kind": "fin-local-backup",
  "schema_version": 2,
  "encryption": {
    "alg": "AES-256-GCM",
    "kdf": "PBKDF2-HMAC-SHA256",
    "iterations": 600000,
    "salt": "<standard base64, 16 random bytes>",
    "nonce": "<standard base64, 12 random bytes>"
  },
  "ciphertext": "<standard base64, AES-256-GCM ciphertext with 16-byte tag>"
}
```

- **Encrypted v2.** The key is PBKDF2-HMAC-SHA256 over the UTF-8 passphrase with
  the 16-byte salt, 600000 iterations and 256 bits. AES-256-GCM uses the
  12-byte nonce and the UTF-8 constant `fin-local-backup:v2` as additional
  authenticated data. The ciphertext is the combined ciphertext and 16-byte tag,
  and its plaintext is the exact v1 JSON document above. The envelope is
  validated strictly (kind, `schema_version` 2, algorithm, KDF, iterations,
  salt/nonce lengths and a non-empty ciphertext) before decryption; the inner
  document then runs the same v1 validator. A wrong passphrase or tampered
  ciphertext is a typed refusal ("The passphrase is wrong or the backup file is
  corrupted") and never touches the ledger.
- **Passphrase safety.** The passphrase is never stored on the device or in the
  backup. There is no recovery: if you lose the passphrase, the encrypted backup
  cannot be restored. Leave the passphrase empty for the existing plaintext v1
  behavior, which still warns that anyone can read the file.
- **Compatibility and limits.** Restore accepts both v1 plaintext and v2
  encrypted files; a v1 file ignores an unused passphrase field. Both formats
  share the 10 MiB cap on input and output and the same atomic replace.
- **Projection.** Every array uses the server `*Out` shape in snake_case, with
  `id`, the entity fields, `version`, `created_at` and `updated_at`. Each
  array is ordered by `(created_at, id)`. There are no tombstones, no
  `deleted_at` and no `user` object, so a server `/v1/export` is not a
  valid local backup.
- **Normalized.** Room's version 0 becomes 1 in the file and after a restore,
  `rollover` is a JSON boolean, UUIDs are canonical lowercase and every
  timestamp is ISO-8601 UTC. A local row without a stamp borrows the export
  time so the document always satisfies its own contract.
- **Validated first.** A file over 10 MiB, invalid UTF-8, invalid JSON, a wrong `app`,
  `kind` or `schema_version`, duplicate ids, non-canonical UUIDs, bad
  currencies, dates or enums, zero transaction amounts, non-positive
  budget/subscription/goal amounts, dangling references and a broken category
  tree are rejected before anything is written. Every message names the path
  and row (`accounts[2].currency`).
- **Atomic replace.** One Room transaction deletes the seven mirrors, the outbox
  (conflicts included) and the cursor, then writes the restored rows. A failure
  leaves the previous ledger, outbox, cursor, conflicts and profile unchanged.
- **Sync after restore.** The device `profile_id` stays; the backup
  `base_currency` is adopted. The outbox is cleared, the cursor is reset to
  `last_seq = 0, bootstrap_done = false`, and one `create` with base version
  0 is queued per restored row, so connecting later to an empty server uploads
  the restored ledger. Categories are queued parent-first so the server accepts
  the tree. A restored archived account is queued with `archived: true` so the
  upload keeps its archived state. The remaining payloads are the server create
  schema only (no id, version or timestamps).
- **Local only.** A server profile keeps the server export and sync contract;
  the card is hidden and both operations return a typed message. The
  **Use server data** confirmation in the connect flow offers **Export backup**
  before it replaces the ledger.
- **Plaintext by default.** Without a passphrase the file is not encrypted:
  anyone who opens it can read the ledger; store it somewhere safe and never
  commit it.

## Database encryption

`fin.db` is encrypted at rest with SQLCipher (`net.zetetic:sqlcipher-android`
4.21.0). Room schema v3, migrations 1 -> 2 and 2 -> 3, the backup format and
sync semantics are unchanged; Room opens the file through
`SupportOpenHelperFactory(passphraseBytes)`.

- **Key custody.** A random 32-byte passphrase is generated once and stored as
  64 lowercase hex characters only inside `EncryptedSharedPreferences`
  (`fin_secure_db_key`; AES-256-SIV keys, AES-256-GCM values, master key
  AES-256-GCM in the Android Keystore, the same pattern as `TokenStore`). The
  passphrase is never logged, never stored in Room, never exported in a backup
  and is not gated by a user passphrase or biometric. `DatabaseKeyStore`
  serialises get-or-create, commits the write and verifies the read-back; a
  Keystore or `EncryptedSharedPreferences` failure raises a typed
  `DatabaseKeyException` and never falls back to plaintext.
- **Plaintext migration.** On first open after upgrading, `FinDatabase.build`
  loads the SQLCipher native library, resolves the key and checks the header of
  an existing `fin.db` for the 16-byte plaintext `SQLite format 3\0` header. If
  present, it opens the plaintext file with the raw SQLCipher `SQLiteDatabase`
  (empty password), `ATTACH`es `fin.db.encrypted.tmp` with the same passphrase
  as `KEY`, runs `SELECT sqlcipher_export('encrypted')`, detaches and closes,
  verifies the temp copy opens with the passphrase and passes
  `PRAGMA cipher_integrity_check`, deletes stale `-wal`/`-shm` sidecars and
  atomically replaces `fin.db`. A failure removes only the temp file and leaves
  the original database intact; it raises a typed
  `DatabaseEncryptionException.MigrationFailed`.
- **Key-loss recovery.** There is no recovery key. If the Keystore-wrapped key
  is lost or unreadable (app data cleared, Keystore reset or invalidated, a
  device restore without the key), or an encrypted `fin.db` exists with no
  stored key (`DatabaseKeyException.Missing`), the ledger cannot be decrypted
  and no new key is generated over it. The only recovery is clearing app data
  and starting a fresh local ledger, or restoring a backup exported earlier;
  export a backup before changing devices. A wrong key is reported as
  `DatabaseEncryptionException.WrongKey`.
- **Instrumented test pending.** JVM tests cover key generation, hex format,
  persistence, typed failures and plaintext-header detection. The plaintext ->
  encrypted migration instrumented test lives in
  `app/src/androidTest/.../DatabaseEncryptionMigrationTest.kt` and compiles, but
  has not been run on a device or emulator in this environment.

## Limits

- **Encrypted database, no user secret.** `fin.db` is SQLCipher-encrypted with a
  random key wrapped by the Android Keystore in `EncryptedSharedPreferences`;
  there is no user passphrase or biometric gate, so anyone with an unlocked
  device and the app's Keystore access can read the ledger. Clearing app data
  removes the key and `fin.db` (and the outbox) and makes the old ledger
  unrecoverable; see [Database encryption](#database-encryption). Backups are
  encrypted only when exported with a passphrase.
- **Single user per install.** A server sign-out clears the local ledger; a
  local sign-out keeps it. There is no multi-account switching.
- **Offline mirror scope.** The seven synced entities plus categories,
  budgets, goals and subscriptions are fully editable in the local ledger, and
  the More screens (forecast, AI, receipts, CSV/PDF imports, plan, framework,
  categorization rules, goal milestones) run on the device with no server.
  Connecting to a server later uploads the seven-entity outbox plus the
  device-local transfers, planning settings, planned events, reminders,
  investments, goal milestones and AI providers (metadata + saved keys); those
  rows are then cleared locally on success. Framework documents and import
  preview history stay device-local and are not uploaded. Transfers are
  create/delete only (no edit); full account deletion is still not implemented
  on Android (archive instead), and changing an account currency is refused
  while live transactions exist. A local profile starts with one seeded `Cash`
  account and seven categories.
- **Bounded conflict UI.** Conflicts are resolved per mutation (use server or
  retry), not merged field by field.
- **Background timing is the OS's.** WorkManager starts the 6-hour job when the
  device and the system allow it; there is no foreground service.
- In local mode, Home and Reports read Room; in server mode they read the API
  and report an unreachable API instead of falling back to the Room mirror.
- No biometric re-authentication and no app-level PIN.
- Runtime install is not exercised in this environment (no emulator/device); the
  debug APK and the full JVM test suite are the verification.
- `androidx.security:security-crypto` is deprecated upstream. Both stores are
  isolated behind `data/auth/TokenStore.kt` and `data/db/DatabaseKeyStore.kt`;
  migrating them to a Keystore-backed DataStore is a contained follow-up.
- The SQLCipher plaintext -> encrypted migration instrumented test compiles but
  has not been executed on a device or emulator yet; the JVM suite and debug
  APK are the verification in this environment.
- Device management lists and revokes sessions, and the login screen supports
  password reset; email verification UI is still not implemented. The connect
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

`fin.db` (Room schema v5, encrypted with SQLCipher, exported to `app/schemas/`) has
nineteen tables; the v4 -> v5 migration adds `category_rules` and `local_upload_markers` and keeps every
existing row (the earlier v3 -> v4 migration added the feature fields and device-local tables):

| Table | Contents |
| --- | --- |
| `accounts`, `categories`, `transactions`, `subscriptions`, `budgets`, `goals`, `fx_rates` | the seven sync mirrors; ids/versions/soft deletes and the API payload fields (bucket, transfer_id, direction, priority, source) |
| `outbox_mutations` | one pending `create`/`update`/`delete` per entity, stable `mutation_id`, `base_version`, canonical payload, conflict state |
| `sync_state` | `last_seq`, `last_sync_at`, `bootstrap_done` and the per-install client UUID |
| `planning_settings`, `planned_events`, `reminders`, `investments`, `goal_milestones` | device-local planning data for Plan and Framework apply (uploaded on connect to an empty server) |
| `framework_documents`, `local_ai_providers`, `local_imports` | device-local framework previews, AI provider metadata (keys stay in Keystore-backed storage) and import previews; providers upload on connect, framework documents and import previews stay local |
| `category_rules`, `local_upload_markers` | learned AI category rules (uploaded via categorization on connect when applicable) and per-row markers that make connect-time device-local uploads resumable |

Money is stored as Long minor units and dates as ISO-8601 strings. DAO reads are
Flows filtered by `deleted_at IS NULL`; every multi-row write (bootstrap replace,
push outcome, pull page, local seed, backup restore) is a single Room transaction.
Tokens and the local profile never enter Room. Categories, budgets, goals and
subscriptions write their mirror tables and `outbox_mutations`; device-local
tables are uploaded in a separate connect phase (never as unlinked transaction
creates) and backed up only as the seven-entity projection; see
[Backup and restore](#backup-and-restore).

## Layout

```
app/src/main/java/com/artur282/fin/
  FinApp.kt                     application + hand-rolled container
  MainActivity.kt               edge-to-edge host
  data/SessionRepository.kt     session state, local sign-out and server wipe
  data/MovesRepository.kt       offline create/edit/delete + outbox coalescing
  data/AccountsRepository.kt    offline account create/edit/archive + outbox coalescing
  data/LedgerReader.kt          read seam shared by the API and the local ledger
  data/auth/TokenStore.kt       encrypted token and local-profile storage
  data/auth/ProfileStore.kt     local profile contract
  data/local/                   local profile, seed, Room ledger, connect/upload,
                                backup format/validator/encryption/restore and the
                                server-less feature layer: LocalFeatureApi,
                                LocalEntityWriter, LocalFormulas, LocalFrameworkParser,
                                LocalImports, LocalPdfImports, LocalCategorization,
                                LocalTransfers, LocalAiRepository/LocalAiClient/Prompts/Parsing,
                                EncryptedLocalAiKeyStore
  data/api/                     Ktor client, DTOs, error envelope, sync endpoints
  data/db/                      Room entities, DAOs, SQLCipher database, key store,
                                plaintext migration, payload mapping
  data/sync/                    SyncEngine, SyncStore/SyncApi contracts, worker, scheduler
  domain/                       Money and BaseUrl (pure Kotlin, unit tested)
  ui/                           theme, Señal primitives, welcome/connect and one package per tab
  ui/features/                  More hub, budgets, goals, subscriptions, forecast, AI,
                                receipts, imports, categories and their view models
  ui/moves/                     Moves, move detail, transfers, delete confirmation
  ui/settings/                  Settings, FX rates, backup, server export and devices
  ui/login/                     Sign-in, registration, forgot/reset password
app/src/test/java/com/artur282/fin/
  MoneyTest.kt  BaseUrlTest.kt
  data/api/FinApiClientTest.kt  401 refresh + error envelope (MockEngine)
  data/db/LocalStoreTest.kt     Robolectric Room tests
  data/db/DatabaseKeyStoreTest.kt  random 32-byte key, hex, persistence, typed failures
  data/db/DatabaseEncryptionTest.kt  plaintext SQLite header detection
  data/local/LocalBackupEncryptionTest.kt  portable v2 vector, salt/nonce randomness
  data/local/LocalBackupFormatTest.kt      envelope, validation matrix, encryption, 10 MiB cap
  data/local/LocalBackupRepositoryTest.kt  round-trip, encryption, atomic replace, outbox reset
  ui/settings/BackupViewModelTest.kt       passphrase export/restore and typed errors
  data/AccountsRepositoryTest.kt   account validation, coalescing and payload contracts
  data/sync/SyncEngineTest.kt   bootstrap/push/conflict/pull/offline/replay fakes
  data/sync/SyncWorkerTest.kt   worker result mapping
  ui/accounts/AccountsViewModelTest.kt  account form, archive and sync hook
  ui/features/FeatureViewModelsTest.kt  budgets, goals, subscriptions, forecast,
                                        AI ask/providers, receipts, imports, reports AI
app/src/androidTest/java/com/artur282/fin/data/db/
  DatabaseEncryptionMigrationTest.kt  plaintext -> SQLCipher migration (device run pending)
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
