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
- Settings for the local profile, base currency and connecting a server.

## What needs a server

Forecast, CSV/PDF imports, the AI assistant, full export, device management and
subscription detection are server features. In local mode the app says so and points to
Settings instead of failing silently.

## Connecting a server later

1. Open **Settings → Connect to a server**.
2. Enter the API URL, email and password. On Android, a rejected first login registers
   the first user when the server has none; on desktop, create the first user from the
   server's web page or CLI, then connect.
3. If the server account is empty, Fin uploads the local ledger, then syncs. On success
   the profile becomes a server profile and the data stays on the device.
4. If the server already has data, Fin does **not** upload. Choose **Use server data**
   (destructive: the local ledger is cleared and replaced) or **Cancel**.

A failed upload leaves the local profile and its data untouched. A push conflict stops
before the bootstrap, so the rejected row stays in the local ledger and remains editable.
The local outbox is the upload record, so retrying is safe: mutations are idempotent by
`mutation_id`.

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

## Data safety

A local profile is a real ledger. Deleting the app data or choosing **Delete local
data** removes it; keep a device backup or connect an empty server before deleting it.