# Local-first Fin

Fin works on the device with no server. A server is optional: use it when you want the
same ledger on more than one device.

## First run

Android and the desktop app show two choices:

- **Use on this device** creates a local profile. No URL, email, password or network is
  required. Fin seeds a `Cash` account and a starter set of categories so you can add a
  move immediately.
- **Connect to a server** uses the existing Fin API. The web app in a browser keeps the
  normal login page.

## What works locally

- Dashboard and account balances.
- Accounts, categories and transactions, including offline edits. Currency codes are the
  current 3-10 uppercase alphanumeric codes (`USDC`, `USDT`) across accounts, transactions,
  budgets, goals, subscriptions and FX rates. Categories carry the optional needs/wants/
  savings bucket, goals carry priority and compute their progress, required monthly amount
  and months left from the linked account balance, and budgets accept the weekly period.
  Transactions can be edited and deleted in the local profile through the same collection
  routes. On Android, accounts can also be created, edited, archived and unarchived beyond
  the seeded `Cash` account: the list filters All / Active / Archived, writes validate the
  API rules (currency change is refused while live transactions exist), and edits coalesce
  into the pending outbox mutation.
- When the local base currency changes before the seeded `Cash` account has any
  transaction, the seeded account follows the new base currency (onboarding currency step).
- FX rates: both profiles have an **FX rates** card in Settings to list, add and delete
  per-user rates. Rates carry a `source` label (default `manual`; desktop local mirror
  schema v5 and backups preserve it). The card shows the default currency and the other
  currencies in use, offers one primary **Update online rates** action for those
  currencies, and a manual form anchored to the default currency (`From`, `Rate`, `To`,
  live `1 EUR = 1.08 USD` preview, Date/Source under More options). A per-pair **Fetch
  online rate** fills that form without saving. Online lookup uses the free, keyless
  `open.er-api.com` endpoint (`/v6/latest/<base>`); only the base currency code is sent,
  the rate date is the provider's UTC update date, and the result is saved as a normal
  rate with source `open.er-api.com`. Rates list as `1 EUR = 1.08 USD` with older dates
  collapsed and no raw micros. Nothing is fetched in the background.
  Android (Room schema v5) and desktop (SQLite schema v5) mirror `fx_rates` alongside the
  other six entities; local backups include optional `fx_rates`.
- Android local **feature parity** (issue #106): Home, Moves, Accounts, Reports and
  Settings as before, plus the whole **More** tab with no server connection:
  Budgets (weekly/monthly/quarterly/yearly status, suggestions, create/edit/delete),
  Goals (priority, linked-account progress, required monthly, months left and buffer),
  Subscriptions (manual create/edit with `direction` expense/income, confirm/ignore/
  cancel/delete and on-device detection), Forecast, AI Ask (provider metadata in Room,
  API key in Android Keystore-backed `EncryptedSharedPreferences` file
  `fin_secure_ai_keys`, direct provider calls, bounded local context, citations,
  attachments and Confirm/Discard drafts for transactions, recurring items, goals and
  budgets), AI providers (add/test/remove without echoing the key, `mock` works offline),
  Receipts OCR (vision provider, deterministic category suggestion and duplicates),
  monthly summary and anomaly explanation, CSV Imports (mapping inference, preview,
  commit and duplicate skipping), Plan (allocation, 50/30/20 settings, projection,
  plan vs real, runway, planned events with settle/post/recurrence, reminders and
  investments) and Framework (deterministic Spanish/English parse plus optional AI
  draft, preview and per-section apply). Reports shows the AI summary and anomalies
  cards in local mode too. See [Limits](#limits) in the Android README for the remaining
  limits.
- Android **remaining local parity** (issue #107): linked two-account transfers in Moves
  (create/delete in both profiles; local writes two linked `source=transfer` rows with a
  shared `transfer_id`, excluded from reports/budgets/forecast/anomalies/summaries and
  uploaded on connect through `POST /v1/transfers`, never as unlinked outbox creates);
  CSV **and PDF** imports (pdfbox-android text-table extraction to canonical CSV, scanned
  PDFs rendered up to 10 pages and OCR'd through the local vision provider with typed
  errors such as encrypted/invalid/no vision provider, 10 MiB/50-page/1000-row/10000-cell
  caps); learned **AI category rules** and categorization (rule confidence 95 when the
  category kind matches the sign, then counterparty history, name match and the enabled
  provider as fallback; bulk preview/apply, rule list/delete, automatic rule learning on
  manual category corrections); **goal milestones** (create/delete, reached from linked
  account progress); server-mode Settings **server export** (`/v1/export` saved as
  `fin-export-YYYY-MM-DD.json`), **device/session management** (list/revoke devices,
  current-device revoke signs out) and **password reset** from the login screen; and
  **connect-time upload of device-local data** to an empty server before the bootstrap
  replace (transfers, non-default planning settings, planned events, reminders,
  investments, goal milestones and AI providers with their Keystore-backed keys, cleared
  from the device after success; a failed upload stops before bootstrap and resumes
  safely on retry). Framework documents and import preview history remain device-local.
- Desktop local **Ask** (the default view at `/`): configure a provider and API key in
  **Settings → AI providers**. Provider metadata (provider, model, optional base URL,
  enabled flag, last use/error) lives in localStorage under
  `fin:local-ai-providers:<profileId>`; API keys live only in the OS keyring under the
  `fin-desktop` service (`ai-provider:<id>`) with no plaintext fallback. Ask builds a
  bounded read-only context from the local ledger (`/v1/accounts`, balances, categories,
  recent transactions, monthly report, budget status, subscriptions, goals, FX rates) and
  calls the provider directly from the Rust bridge (OpenAI-compatible providers, Anthropic
  and Gemini; `mock` works offline). Answers validate citations against that context and
  return draft `create_transaction` actions with duplicate warnings; the user still
  confirms/discards each draft. JPEG/PNG/WebP images are supported; PDF attachments are
  rejected locally. Server-only AI endpoints (receipt OCR, monthly summary, anomalies,
  categorization, framework parsing) say they are unavailable locally and never ask for a
  server. In a local profile the sync bar and server-only navigation items are hidden.
- Subscriptions: recurring expenses and recurring income (`direction` expense/income) can be added and edited by hand in local and server profiles; detection stays a server feature (the page shows a localized local notice). Budget suggestions from the last three months (`/v1/budgets/suggestions`) are computed on the device for local profiles. Local Ask also drafts recurring items (`create_subscription`), savings goals (`create_goal`) and budgets (`create_budget`) besides transactions, with the same Confirm/Discard flow.
- Monthly reports and budget status, computed on the device with the same rules as the
  server. Foreign-currency rows convert to the selected currency using the latest rate on
  or before each transaction date (direct pair then reciprocal, integer micros, rounding
  half away from zero). Reports show converted and excluded counts plus the applied rates;
  budget status responses carry the same metadata. Rows with no applicable rate stay
  excluded; when no conversion happens the legacy single-currency note is kept (ADR 0009).
- Subscriptions, budgets and goals lists and edits.
- Local backup: export the ledger to a versioned JSON file (plaintext v1 or optional
  encrypted v2 envelope) and restore it without a server. See
  [Backup and restore](#backup-and-restore).
- Settings for the local profile, base currency, FX rates, connecting a server and backup
  passphrases.
- The local ledger is encrypted at rest with SQLCipher on both Android and desktop; see
  [Database encryption at rest](#database-encryption-at-rest).

## What needs a server

Android also implements server export, device/session management and password reset for
server profiles; local profiles use local backup. Transfers are create/delete only (no
edit), and full account deletion is not implemented on Android. Framework documents and
import preview history stay device-local after connecting a server. Web and desktop local
profiles still treat forecast, imports, receipt OCR, planning, subscription detection and
server-only AI endpoints as server features and show a localized device-only notice
there; Android local profiles compute them on the device. Desktop local Ask and the
online FX lookup work without a server. In local mode unavailable features say they are
not available on this device and never ask the user to connect to a server (the local
backup is a separate local feature).

## Connecting a server later

1. Open **Settings → Connect to a server**.
2. Enter the API URL, email and password. On Android, a rejected first login registers
   the first user when the server has none; on desktop, create the first user from the
   server's web page or CLI, then connect.
3. If the server account is empty, Fin uploads the local ledger (including FX rates and
   archived account state), then syncs. On Android it also uploads the device-local data
   before the bootstrap: transfers (through `POST /v1/transfers`), non-default planning
   settings, planned events, reminders, investments, goal milestones and local AI
   providers (metadata plus their Keystore-backed keys), clearing that device-local data
   after success. Framework documents and import preview history stay device-local. On
   success the profile becomes a server profile and the data stays on the device.
4. If the server already has data, Fin does **not** upload. Choose **Use server data**
   (destructive: the local ledger is cleared and replaced) or **Cancel**. Before
   confirming, use **Export backup** if you want a copy of the local ledger.

A failed upload leaves the local profile and its data untouched. A push conflict stops
before the bootstrap, so the rejected row stays in the local ledger and remains editable.
The Android connect flow also marks each uploaded device-local row (and an in-progress
connect marker) so a failed connect can resume safely without duplicating uploads on
retry. The local outbox is the upload record, so retrying is safe: mutations are
idempotent by `mutation_id`.

On desktop, connecting persists the refreshed server session in the OS keyring: the
refresh token, normalized server base URL and account email are stored under the
`fin-desktop` service, while the short-lived access token stays in memory only.
`local_restore_session` restores the session on restart by rotating the token;
`local_refresh_session` rotates it on a 401 and overwrites the keyring entry before
returning the new access token. Sign-out (`local_clear_credentials`) and any 401 clear the
keyring entry. If the keyring is unavailable the command returns a typed error; a login
still succeeds as a memory-only session with an explicit notice, and nothing is written to
a plaintext file or SQLite. A server profile whose session cannot be restored renders the
device copy with a server-session-expired notice.

## Database encryption at rest

Both local ledgers are always encrypted with SQLCipher; neither app opens or creates the
ledger as plaintext (ADR 0010).

### Desktop

`fin.db` is opened with `rusqlite` `bundled-sqlcipher` (system OpenSSL on Unix, statically linked vendored OpenSSL on Windows), keyed before any
schema or PRAGMA runs. Key custody order:

1. `FIN_DESKTOP_DB_KEY` — explicit override of 64 hex characters. It wins and does not
   write the OS keyring or a key file.
2. OS keyring entry `fin-desktop` / `database-key` when the keyring is available.
3. Per-database `<db>.key` file (for example `fin.db.key`) with 32 random bytes as 64
   hex characters, written atomically with mode `0600` on Unix.

If the keyring and key file both exist they must hold the same key; a mismatch is the
typed `KeySourceConflict` and neither source is modified. An available keyring with no
entry adopts an existing key file instead of generating a new one, and a keyring write
failure falls back to the key file. A missing key for an existing encrypted ledger is
`MissingDatabaseKey`, a wrong key or unrecognized file is `WrongDatabaseKey`, and an
invalid override or key file is `InvalidDatabaseKey`. None of these falls back to
plaintext or deletes the data.

An existing plaintext `fin.db` migrates on first open: a temporary encrypted copy is
built with `ATTACH ... KEY` and `sqlcipher_export`, opened with the key and checked with
`PRAGMA integrity_check`, and only then replaces the original atomically after the stale
`-wal`/`-shm` sidecars are removed. A failure cleans temporary files and leaves the
original untouched.

### Android

`fin.db` is opened with `net.zetetic:sqlcipher-android` `4.21.0` through Room's
`SupportOpenHelperFactory`. `libsqlcipher.so` ships in the APK. A random 32-byte
passphrase is generated once and stored only inside `EncryptedSharedPreferences`
(`fin_secure_db_key`) as 64 lowercase hex characters, encrypted by keys from the Android
Keystore. Key generation/persistence failures are typed (`DatabaseKeyException`) and
there is no plaintext fallback.

A plaintext `fin.db` migrates in place before Room opens: the raw SQLCipher database runs
`ATTACH`/`sqlcipher_export`/`DETACH` into a temporary encrypted file, preserves
`user_version`, verifies the copy with `PRAGMA cipher_integrity_check`, removes stale
`-wal`/`-shm` sidecars and atomically replaces the original. Failures clean only the
temporary file and preserve the original with a typed error; a wrong key is reported as
a wrong-key error.

### Key loss and recovery

There is no recovery key or UI key reset. On desktop, losing all key sources (keyring
entry, `<db>.key` file and any `FIN_DESKTOP_DB_KEY` override) makes the encrypted ledger
unrecoverable. On Android, losing the Keystore-wrapped key (cleared app data, Keystore
reset or invalidation, a device restore without the key) or an encrypted database with no
stored key makes `fin.db` unreadable and no new key is generated over it.

The recovery path is an earlier exported backup: restore it on a fresh or cleared
install, or clear app data to start a new local ledger. Export a backup before
uninstalling, clearing app data or changing devices. Backups are encrypted separately
only when exported with a passphrase (v2) and never contain the database key, so
restoring a backup does not need the old key. Copying a live encrypted desktop `fin.db`
by hand does need its key file (or the matching keyring entry/`FIN_DESKTOP_DB_KEY`).

### Tradeoffs and pending verification

- The desktop `<db>.key` fallback is weaker custody than the OS keyring: the key sits on
  the same disk and is readable by any process running as the same user or a copy of the
  data directory. `FIN_DESKTOP_DB_KEY` is visible in the process environment while set.
- Android has no user passphrase or biometric gate; anyone with an unlocked device and
  the app's Keystore access can read the ledger.
- SQLCipher adds native dependencies (`bundled-sqlcipher` with system OpenSSL on Unix desktop and vendored static OpenSSL on Windows,
  `libsqlcipher.so` in the APK, increasing APK size).
- The Android instrumented plaintext-to-encrypted migration test compiles but has not run
  on a device or emulator; physical-device verification remains pending (issue #16).
- Server PostgreSQL volumes and dumps remain unencrypted at rest; protect the host and
  backup storage.

## Backup and restore

A local profile can export its ledger without a server:

1. Open **Settings → Backup**.
2. Choose **Export backup**. Fin writes `fin-backup-YYYY-MM-DD.json`.
3. To restore, choose **Restore backup**, pick the file, review the counts and confirm.
   Restore replaces the local ledger; it does not merge.

The backup is a versioned JSON document with `app: "fin"`,
`kind: "fin-local-backup"`, `schema_version: 1`, the profile base currency and the seven
financial entities (accounts, categories, transactions, subscriptions, budgets, goals and
optional `fx_rates`). It contains no tokens or tombstones. Android and desktop can restore
the same file. Older v1 files without `fx_rates` restore with no rates.

Without a passphrase the file is plaintext v1: anyone who opens it can read the ledger, so
store it somewhere safe. With an optional passphrase, export writes the portable encrypted
v2 envelope instead:

```json
{
  "kind": "fin-local-backup",
  "schema_version": 2,
  "encryption": {
    "alg": "AES-256-GCM",
    "kdf": "PBKDF2-HMAC-SHA256",
    "iterations": 600000,
    "salt": "<standard base64, 16 bytes>",
    "nonce": "<standard base64, 12 bytes>"
  },
  "ciphertext": "<standard base64, ciphertext||16-byte tag>"
}
```

The key is PBKDF2-HMAC-SHA256 over the UTF-8 passphrase with the 16-byte salt, 600000
iterations and 32 bytes; AES-256-GCM uses the 12-byte nonce and UTF-8 AAD
`fin-local-backup:v2`. The decrypted plaintext is the exact v1 document above. Android and
desktop share the same byte format and fixed test vector. A wrong passphrase or tampered
ciphertext returns the typed wrong-passphrase error (`The passphrase is wrong or the
backup file is corrupted`) and never touches the ledger. A v2 file without a passphrase
returns a typed needs-passphrase error; an unused passphrase is ignored when importing a
v1 file. The passphrase is never stored on the device or in the backup and cannot be
recovered: losing it makes the encrypted backup unrecoverable.

Backups are encrypted separately from the database at rest and never include the
database encryption key; the backup passphrase and the database key are independent (see
[Database encryption at rest](#database-encryption-at-rest)).

Both formats are capped at 10 MiB on the input file, the plaintext document and the
encrypted output. Restore validates the whole document before writing, replaces the ledger
atomically, adopts the backup base currency and keeps the device profile id. It clears the
local outbox, conflicts and cursor, then re-enqueues the restored rows (categories
parent-first; archived accounts with `archived: true`) so a later connection to an empty
server uploads them. A rejected file leaves the ledger, outbox, conflicts, cursor and
profile unchanged. Server profiles keep using the server export from Settings.

## PWA app shell

The web build ships a manifest with Señal colors and a service worker
(`apps/fin-web/public/sw.js`) registered only in production with a versioned URL
(`/sw.js?v=<version>`). It is an app-shell cache, not an offline finance store:

- Navigation requests are network-first, falling back to the cached `/index.html` when
  offline.
- Same-origin static assets (HTML, manifest, icon, `/assets/`, `/fonts/` and common
  static extensions) are cache-first with a versioned `fin-static-<version>` cache; old
  versions are deleted on activation.
- `/v1/**`, `/health/**`, `/sw.js`, non-GET requests and cross-origin requests are
  bypassed. API responses, tokens and financial data are never cached by the service
  worker.
- The Compose web service serves `/sw.js` with `no-cache`.

Browser offline data and auth behavior are unchanged: the browser still needs the API for
reading and writing data, so offline local data in a browser still requires the desktop
native local mode. The service worker only lets the installed app shell load offline.

## Limitations in this slice

- One profile per install; multi-profile and multi-user sharing are out of scope.
- Local databases are SQLCipher-encrypted at rest, but there is no recovery key: losing
  every desktop key source or the Android Keystore-wrapped key makes the existing ledger
  unreadable (see [Database encryption at rest](#database-encryption-at-rest)). Encrypted
  backups are optional; plaintext v1 remains the default, and backups never include the
  database key.
- The desktop `<db>.key` fallback is weaker custody than the OS keyring (same-disk key
  material), Android has no user passphrase or biometric gate, SQLCipher adds native
  dependencies and APK size (`libsqlcipher.so`), and the Android plaintext-to-encrypted
  migration instrumented test compiles but has not run on a device or emulator yet.
- Desktop server credentials live in the OS keyring; if it is unavailable, login falls
  back to a memory-only session with a notice. Credentials are never stored in plaintext
  files or SQLite.
- Uploading into a server account that already has financial data is intentionally not
  supported. Use an empty account or replace the local data explicitly.
- Android accounts support create/edit/archive/unarchive but not delete on device; archive
  instead. Categories, subscriptions, budgets and goals remain read-only mirrors on
  Android.
- Local backups are replace-only, not a merge. Server profiles keep using the server
  export.
- Forecast, imports, receipt OCR and the server-only AI endpoints (monthly summary,
  anomalies, categorization, framework parsing) remain server-only in local mode. Desktop
  local Ask works with the user's provider key in the OS keyring; Android Ask remains
  server-mode only. Online FX lookup requires internet access and the provider
  (`open.er-api.com`) being reachable; offline entry remains manual.
- PWA offline support is the app shell only; browser local data still requires the
  desktop native local mode.

## Data safety

A local profile is a real ledger. Use **Settings → Backup → Export backup** before
uninstalling, clearing app data, changing devices or replacing the local data with a
server copy. With a passphrase the backup is encrypted; without one it is plaintext, so
protect it. Deleting the app data without a backup loses the local ledger, and on
Android it also removes the Keystore-wrapped database key; an existing encrypted
`fin.db` cannot be decrypted after key loss, so restore a backup on a fresh or cleared
install instead. On desktop, copying a live encrypted `fin.db` by hand requires copying
its `<db>.key` file too (or reusing the matching keyring entry or `FIN_DESKTOP_DB_KEY`);
backups exported by the app do not need the database key.
