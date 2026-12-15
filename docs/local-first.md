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
- Accounts, categories and transactions, including offline edits. On Android, accounts can
  also be created, edited, archived and unarchived beyond the seeded `Cash` account: the
  list filters All / Active / Archived, writes validate the API rules (currency change is
  refused while live transactions exist), and edits coalesce into the pending outbox
  mutation.
- FX rates: both profiles have an **FX rates** card in Settings to list, add and delete
  manual per-user rates. Android (Room schema v3) and desktop (SQLite schema v4) mirror
  `fx_rates` alongside the other six entities; local backups include optional
  `fx_rates`.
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

## What needs a server

Forecast, CSV/PDF imports (including scanned-PDF OCR fallback), the AI assistant, receipt
OCR, full server export, device management, password reset/email verification and
subscription detection are server features. In local mode the app says so and points to
Settings (or shows a server-required notice, for example on `/receipts`) instead of
failing silently. The local backup is a separate local feature.

## Connecting a server later

1. Open **Settings → Connect to a server**.
2. Enter the API URL, email and password. On Android, a rejected first login registers
   the first user when the server has none; on desktop, create the first user from the
   server's web page or CLI, then connect.
3. If the server account is empty, Fin uploads the local ledger (including FX rates and
   archived account state), then syncs. On success the profile becomes a server profile
   and the data stays on the device.
4. If the server already has data, Fin does **not** upload. Choose **Use server data**
   (destructive: the local ledger is cleared and replaced) or **Cancel**. Before
   confirming, use **Export backup** if you want a copy of the local ledger.

A failed upload leaves the local profile and its data untouched. A push conflict stops
before the bootstrap, so the rejected row stays in the local ledger and remains editable.
The local outbox is the upload record, so retrying is safe: mutations are idempotent by
`mutation_id`.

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
- Room and SQLite are not encrypted at rest yet (SQLCipher/at-rest database encryption is
  tracked as follow-up issue #53). Encrypted backups are optional; plaintext v1 remains the
  default.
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
- Forecast, imports, AI and OCR remain server-only in local mode.
- PWA offline support is the app shell only; browser local data still requires the
  desktop native local mode.

## Data safety

A local profile is a real ledger. Use **Settings → Backup → Export backup** before
uninstalling, clearing app data or replacing the local data with a server copy. With a
passphrase the backup is encrypted; without one it is plaintext, so protect it. Deleting
the app data without a backup loses the local ledger.
