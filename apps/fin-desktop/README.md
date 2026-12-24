# fin-desktop

Tauri 2 desktop shell for Fin. It does not contain UI code: the window loads the
existing build from `apps/fin-web` (Señal design system included there).

## Layout

- `src-tauri/` — Rust shell (Tauri 2, no tray/appindicator/rsvg features).
- `tauri.conf.json` — `frontendDist` points at `apps/fin-web/dist`;
  `devUrl` is Vite at `http://localhost:5173` with `apps/fin-web` dev server.

## Scripts

    npm install
    npm run dev              # tauri dev: starts Vite in ../fin-web, then the window
    npm run build            # tauri build (bundles)
    npm run build:win        # tauri build --bundles nsis (Windows installer)
    npm run build:no-bundle  # tauri build --no-bundle (binary only, no system packages)

`beforeDevCommand` / `beforeBuildCommand` delegate to `../fin-web`, so the web
app stays the single source of UI and keeps its own build/typecheck.

## Linux build environment (Flatpak GNOME SDK WebKitGTK)

The host has no system WebKitGTK. Build against the GNOME SDK sysroot:

    SDK=/home/arthur/.local/share/flatpak/runtime/org.gnome.Sdk/x86_64/51/<hash>/files
    mkdir -p /tmp/opencode/gnome-sdk
    ln -sfn "$SDK" /tmp/opencode/gnome-sdk/usr
    export PKG_CONFIG_PATH="$SDK/lib/x86_64-linux-gnu/pkgconfig:$SDK/lib/pkgconfig"
    export PKG_CONFIG_SYSROOT_DIR=/tmp/opencode/gnome-sdk
    export RUST_FONTCONFIG_DLOPEN=1

Then, from `apps/fin-desktop`:

    npm --prefix ../fin-web run build
    npx tauri build --no-bundle

Do NOT export `LD_LIBRARY_PATH` for the build: the SDK lib directory ships
its own glibc (2.42 on SDK 51) and would poison host tools such as `cargo`,
`cc` and `tail` with `undefined symbol: __pointer_chk_guard`. pkg-config
already reports the sysroot-prefixed `-L` paths, so linking works without it.

Running the binary on a host without WebKitGTK needs the SDK loader and its
helper processes (untested here, serve as a local smoke recipe):

    WEBKIT_EXEC_PATH="$SDK/libexec/webkit2gtk-4.1" \
      "$SDK/lib/x86_64-linux-gnu/ld-linux-x86-64.so.2" \
      --library-path "$SDK/lib/x86_64-linux-gnu:$SDK/lib" \
      ./src-tauri/target/release/fin-desktop

## Windows installer

The desktop shell ships a standard (non-portable) Windows NSIS installer:
`npm run build:win` (or `npx tauri build --bundles nsis`) produces
`src-tauri/target/release/bundle/nsis/Fin_<version>_x64-setup.exe`. It installs
for the current user without an admin prompt and registers an uninstaller; the
raw `fin-desktop.exe` in `target/release` is only for local runs. The build
needs MSVC Build Tools, WebView2 (present on Windows 10/11) and OpenSSL
development files: point `OPENSSL_LIB_DIR` and `OPENSSL_INCLUDE_DIR` at the
folder with `libcrypto.lib`/`libssl.lib` and the headers (for example the
scoop/Light OpenSSL `lib` and `include` directories). The release workflow
builds the installer on `windows-latest`, adds it to the signed `SHA256SUMS`
and uploads it to the GitHub release. The installer is not Authenticode-signed,
so Windows SmartScreen may warn on first launch.

## Automatic updates (GitHub releases)

On startup, an installed build checks the latest published GitHub release of
`artur282/fin` (`FIN_DESKTOP_UPDATE_REPO` can override; `FIN_DESKTOP_UPDATE_URL`
accepts a full latest-release API URL). It compares the release tag `vX.Y.Z`
with the running binary's Cargo version, downloads the platform asset,
`SHA256SUMS` and `SHA256SUMS.sig`, verifies the Ed25519 signature over the exact
checksum bytes with an embedded public key, then verifies SHA-256. Failures
leave the installed app untouched and log to stderr.

- **Linux AppImage:** replaces the running AppImage atomically (temp file next
  to it, chmod 0755, rename); the new version starts on the next launch.
  Requires `APPIMAGE`; dev/binary builds skip.
- **Windows installer:** requires the release asset named `*-setup.exe` (the
  raw portable `.exe` is never used), downloads it to a temp file, verifies its
  SHA-256 and launches it with Tauri's update flags `/P /UPDATE /R`, then exits
  so the per-user installer can replace the installed files and relaunch Fin.
  Dev/Cargo `target/{debug,release}` builds skip.
- `FIN_DESKTOP_AUTO_UPDATE=0` disables the check.
- Updates are signature- and checksum-verified. The release workflow signs
  `SHA256SUMS` with the Ed25519 key from the `DESKTOP_SIGNING_KEY_BASE64` secret
  and publishes `SHA256SUMS.sig` (hex). The public key is committed at
  `src-tauri/keys/updater-signing.pub.pem` and embedded in the binary; a release
  without a valid signature is refused. A compromised GitHub account alone can no
  longer replace a release.
- The private key lives outside the repository (see `docs/release-signing.md`)
  and must be backed up.
- The release workflow builds, signs and verifies the AppImage and the Windows
  installer on `v*` tags.
- The happy download -> verify -> install path is not exercised end to end in CI.

A bundled AppImage is produced by `npm run build` on Linux and the NSIS
installer by `npm run build:win` on Windows; `--no-bundle` is for local binary
builds.

## Self-hosted web origin

Set `FIN_DESKTOP_WEB_URL=https://fin.example.com` to load a self-hosted Fin web
origin instead of the bundled `apps/fin-web/dist`. Use the web origin served by
Caddy (the one that proxies `/v1`), not the API port: page and API stay
same-origin, so the access token and httpOnly refresh cookie work without CORS
changes. Invalid URLs, non-http(s) URLs or URLs with embedded credentials are
ignored and logged (scheme/host/port/path only). Unset or blank keeps the bundled
build.

## Local profile

The shell works with no server. First run shows **Use on this device** and
**Connect to a server**. `local_init` creates the single profile row (stable
profile id, `base_currency`, mode `local`) and seeds one `Cash` account plus
seven categories through the normal local write/outbox path, exactly once and
only on an empty ledger. In local mode the native mirror is the source of truth
online or offline: balances, the monthly report and budget status are computed
in `apps/fin-web/src/lib/local-ledger.ts` with the server rules, and the mirror
reader pages `local_list` so a ledger over 500 rows is never truncated.

`local_profile` reports the profile; `local_set_base_currency` changes the
report currency. A server profile with no restored session renders the device
copy with a `serverSessionExpired` notice instead of the login page.

Desktop server credentials live in the OS keyring behind the
`CredentialStore` trait (`KeyringCredentialStore` at runtime, an in-memory fake
in tests). `local_login` stores the refresh token, normalized server base URL
and account email under the `fin-desktop` keyring service; the short-lived
access token is never persisted and stays in memory in the web page.
`local_restore_session` restores the session on restart by rotating the
refresh token and reading `/v1/me`; `local_refresh_session` rotates the token
again on a 401 and overwrites the keyring entry before returning the new access
token. `local_clear_credentials` (used by sign-out) and any 401 clear the
keyring entry. When the keyring is unavailable the command returns the typed
`CredentialsUnavailable` error; a login still succeeds with a memory-only
session and an explicit notice, and nothing is ever written to a plaintext file
or SQLite. The browser cookie refresh flow is unchanged.

## Offline local store

The Rust side has a native SQLite foundation under `src-tauri/src/local/`: six
entity mirrors plus `profile`, `outbox_mutations`, `conflicts` and `sync_state`,
WAL, foreign keys, stable mutation IDs, outbox coalescing, tombstones and a
transactional pull-batch apply with a version guard. Schema version 3 adds the
single profile row.

The sync slice adds:
- `SyncApi`/`SyncRunner`: bootstrap only with an empty outbox, push in batches of
  100, pull pages of 200, loop guards, and a cursor advanced only by `apply_batch`.
- `SyncHttpClient`: blocking reqwest against `/v1/sync/bootstrap|push|pull` with a
  bearer token, 20s timeout and bounded error excerpts.
- `conflicts`: push conflicts move out of the outbox into a table with the server
  version, payload and reason for the future UI.

Covered by 138 lib tests (`cargo test --lib`).

## Local database encryption (issue #53)

The native ledger is always opened with SQLCipher (`rusqlite`
`bundled-sqlcipher`, compiled against the system OpenSSL; on Windows point
`OPENSSL_LIB_DIR` and `OPENSSL_INCLUDE_DIR` at OpenSSL's `lib` and `include`);
`fin.db` never starts
with the plaintext `SQLite format 3` header, and a new database is keyed before
any schema or PRAGMA runs. WAL, foreign keys, sync, migrations, the outbox and
backup export/restore keep reading and writing through the encrypted connection;
backups remain JSON documents encrypted separately with the v2 passphrase
envelope below.

Key custody order (`src-tauri/src/local/encryption.rs`):
1. `FIN_DESKTOP_DB_KEY` (64 hex characters) explicit override. It wins and does
   not write the OS keyring or a key file.
2. The OS keyring entry `fin-desktop` / `database-key` when available.
3. The per-database `<db>.key` file (for example `fin.db.key`) holding 32 random
   bytes as 64 hex characters, written atomically with mode 0600 on Unix.

When the keyring and the key file both exist they must hold the same key; a
mismatch returns the typed `KeySourceConflict` without modifying either source.
An available keyring with no entry adopts an existing key file instead of
generating a new key, and a keyring write failure falls back to the key file. A
missing key for an existing encrypted ledger returns `MissingDatabaseKey`, a
wrong key or unrecognized file returns `WrongDatabaseKey`, and an invalid
override or key file returns `InvalidDatabaseKey`; no path falls back to
plaintext and the files are preserved.

An existing plaintext `fin.db` is migrated on first open: the app copies the
plaintext database (and WAL/journal) to a hidden sibling, attaches a temporary
SQLCipher database with the key, runs `sqlcipher_export('encrypted')`, detaches,
verifies the encrypted copy opens with the key and passes `PRAGMA
integrity_check`, then moves the old plaintext WAL/SHM aside and atomically
replaces the ledger. The old sidecars are removed only after the swap succeeds;
any failure cleans the temporary files and leaves the original plaintext ledger
untouched.

Limits: losing every key source (keyring entry, key file and env override) makes
the encrypted ledger unrecoverable; there is no recovery code or UI key reset
yet. The `<db>.key` fallback protects against casual inspection only because any
process running as the same user (or a backup of the data directory) can read
it; it is a weaker fallback than the OS keyring. The env override is visible in
the process environment while set.

## Command layer

`withGlobalTauri` is enabled and `src/commands.rs` exposes the local store to the
web build: `local_status`, `local_list` (paged `limit`/`offset`),
`local_profile`, `local_init`, `local_set_base_currency`, `local_conflicts`,
`local_resolve_conflict`, `local_create/update/delete`, `local_sync` and the
connect commands `local_login`, `local_server_empty`, `local_upload` and
`local_use_server` (base URL + access token per call; tokens are never rendered),
plus the session persistence commands `local_restore_session`,
`local_refresh_session` and `local_clear_credentials`. The store lives in the
app data directory behind a mutex, and the shell still starts with typed command
errors when it cannot open. The web build ships a sync bar, a conflict page
(`/conflicts`) and a connect form that appear only when the Tauri bridge exists.

## Local backup and restore

A local profile can export its ledger to a versioned JSON file and restore it
without a server. Settings shows the **Backup** card only in local mode; a server
profile keeps the server export and the `local_*` backup commands refuse it with
a typed message that points at that export.

- `local_export_backup` takes an optional passphrase. With no passphrase it
  returns the plaintext v1 `fin-backup-YYYY-MM-DD.json` document; with a
  passphrase it encrypts the same v1 document inside the portable v2 envelope.
  The webview saves the JSON through a Blob.
- `local_backup_preview` takes the file contents and an optional passphrase,
  decrypts a v2 envelope when needed, validates the inner v1 document and
  reports the entity counts, export timestamp, app version, base currency and
  whether the file is encrypted. It never writes.
- `local_restore_backup` takes the contents and optional passphrase, validates
  again and replaces the ledger in one transaction.

The plaintext v1 document is
`{ app: "fin", kind: "fin-local-backup", schema_version: 1, exported_at,
app_version, profile: { profile_id, base_currency }, accounts, categories,
transactions, subscriptions, budgets, goals }`. Each array is the server `*Out`
projection in snake_case, ordered by `(created_at, id)`, with no tombstone, token
or `user` object. `version` is at least 1, `rollover` is a JSON boolean and
timestamps are ISO-8601 UTC, so Android and desktop restore the same file.

The v2 encrypted envelope is shared byte for byte with Android:
`{ "kind": "fin-local-backup", "schema_version": 2, "encryption": { "alg":
"AES-256-GCM", "kdf": "PBKDF2-HMAC-SHA256", "iterations": 600000, "salt":
"<base64 16 bytes>", "nonce": "<base64 12 bytes>" }, "ciphertext":
"<base64 ciphertext||tag>" }`. The key is PBKDF2-HMAC-SHA256 (UTF-8 passphrase,
16-byte salt, 600000 iterations, 32 bytes), AES-256-GCM uses the 12-byte nonce
and authenticated data `fin-local-backup:v2`, and standard padded base64 wraps
raw values; the ciphertext is the plaintext v1 JSON followed by the 16-byte tag.
Desktop and Android tests assert the same fixed vector. An absent or empty
passphrase on export keeps v1 plaintext; an unused passphrase is ignored when
importing a v1 file. A v2 file without a passphrase reports the typed
encrypted-needs-passphrase error, and AES-GCM authentication failure maps to the
typed wrong-passphrase error (`The passphrase is wrong or the backup file is
corrupted`), leaving the ledger untouched.

The 10 MiB cap applies to the input file, the plaintext document and the
encrypted output. Restore is replace-only and atomic. The whole document is
validated before any write: the v1/v2 envelope, the 10 MiB cap, canonical
lowercase UUIDs, `^[A-Z]{3}$` currencies, calendar dates and ISO-8601 UTC
timestamps, the entity enums, non-zero transaction amounts, positive
subscription/budget/goal amounts, and every cross-entity reference including
category parents and cycles. Errors name the offending path and row. One
transaction then clears the mirror, the outbox, the conflicts and the cursor,
adopts the backup base currency, keeps the device `profile_id`, and re-queues
one `create` (base version 0) per restored row so a later connection to an
empty server uploads the restored ledger. A rejected document leaves every row,
queued mutation, conflict, the cursor and the profile untouched.

Settings shows **Export passphrase (optional)** and **Restore passphrase
(optional)** fields. Leaving the export passphrase empty keeps the plaintext v1
warning; setting one writes a v2 file and the notice says it is encrypted and
cannot be recovered if the passphrase is lost. The passphrase is not stored and
never appears in logs; a lost passphrase makes the backup unrecoverable. The
existing **Use server data** confirmation offers **Export backup** before the
destructive replacement (the plaintext default).

## Offline writes

`local_create`, `local_update` and `local_delete` apply the mirror change and
queue the outbox mutation in one transaction. The optimistic version is the one
the pending mutation will produce (a coalesced create stays at 1, later edits at
pending base + 1), so a sync never bases itself on a speculative version; a pull
at the same version still overwrites the local payload with the server's.

## Offline-first web data layer

When the web build runs inside the Tauri shell with a local profile, the request
layer in `apps/fin-web/src/lib/offline.ts` serves mirrored reads (accounts,
categories, transactions, subscriptions, budgets, goals) online or offline and
queues the writes the REST client exposes: transaction creates only (the web
client has no transaction edit or delete), and creates/updates/deletes for
accounts, categories, subscriptions, budgets and goals. A write returns the
optimistically updated mirror row. Local balances, the monthly report and budget
status are computed from the mirror; forecast, imports, AI, devices and export
stay server-only and fail with a named message. A server profile keeps the
previous rule: the mirror is used when `navigator.onLine` is false, and the sync
bar auto-syncs on an online mount and when the connection returns.

Limits: goal `progress_minor` is 0 offline; an account created offline must sync
before it can be archived; `renewing_days` uses the client's UTC date, which can
differ by a day at a boundary. Server pagination cursors cannot be continued
offline. Very large local ledgers are read page by page over IPC; a Rust-side
aggregate is a follow-up if the per-read cost matters. The local database is
SQLCipher-encrypted and needs its key to open; losing the keyring entry, the
`<db>.key` fallback and any env override makes the ledger unrecoverable (see
Local database encryption above).
