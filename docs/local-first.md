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
- Accounts, categories and transactions, including offline edits.
- Monthly reports and budget status, computed on the device with the same rules as the
  server (base currency only; no FX conversion in v1).
- Subscriptions, budgets and goals lists and edits.
- Local backup: export the ledger to a versioned JSON file and restore it without a
  server. See [Backup and restore](#backup-and-restore).
- Settings for the local profile, base currency and connecting a server.

## What needs a server

Forecast, CSV/PDF imports, the AI assistant, full server export, device management and
subscription detection are server features. In local mode the app says so and points to
Settings instead of failing silently. The local backup is a separate local feature.

## Connecting a server later

1. Open **Settings → Connect to a server**.
2. Enter the API URL, email and password. On Android, a rejected first login registers
   the first user when the server has none; on desktop, create the first user from the
   server's web page or CLI, then connect.
3. If the server account is empty, Fin uploads the local ledger, then syncs. On success
   the profile becomes a server profile and the data stays on the device.
4. If the server already has data, Fin does **not** upload. Choose **Use server data**
   (destructive: the local ledger is cleared and replaced) or **Cancel**. Before
   confirming, use **Export backup** if you want a copy of the local ledger.

A failed upload leaves the local profile and its data untouched. A push conflict stops
before the bootstrap, so the rejected row stays in the local ledger and remains editable.
The local outbox is the upload record, so retrying is safe: mutations are idempotent by
`mutation_id`.

## Backup and restore

A local profile can export its ledger without a server:

1. Open **Settings → Backup**.
2. Choose **Export backup**. Fin writes `fin-backup-YYYY-MM-DD.json`.
3. To restore, choose **Restore backup**, pick the file, review the counts and confirm.
   Restore replaces the local ledger; it does not merge.

The backup is a versioned JSON document with the profile base currency and the six
financial entities. It contains no tokens. Android and desktop can restore the same file.
The file is plaintext: store it somewhere safe. A restore clears the local outbox and
re-enqueues the restored rows so a later connection to an empty server uploads them.
Server profiles keep using the server export from Settings.

## Limitations in this slice

- One profile per install; multi-profile and multi-user sharing are out of scope.
- No FX conversion: local reports use the profile base currency, like the server.
- Room and SQLite are not encrypted at rest yet.
- Desktop server credentials live in memory for the session; a restart without a
  restored session shows the device copy with a reconnect notice, and the native profile
  stays `server`.
- Uploading into a server account that already has financial data is intentionally not
  supported. Use an empty account or replace the local data explicitly.
- Android starts with one seeded `Cash` account; creating more accounts on Android is a
  follow-up. The desktop web UI can create accounts locally.
- Local backups are plaintext JSON and restore replaces rather than merges. Server
  profiles keep using the server export.

## Data safety

A local profile is a real ledger. Use **Settings → Backup → Export backup** before
uninstalling, clearing app data or replacing the local data with a server copy. The
backup file is plaintext; protect it. Deleting the app data without a backup loses the
local ledger.