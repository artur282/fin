# ADR 0010 — database encryption at rest

**Date:** 2026-12-15
**Status:** accepted

## Context

ADR 0007 made the Android Room database and the desktop native SQLite mirror the source
of truth in local mode, but left both unencrypted at rest as a declared follow-up
(issue #53). A local profile holds the full financial ledger on a phone or desktop, so a
stolen device, a copied data directory or a file-level backup of the data directory
would expose every account, transaction, balance and FX rate in plaintext.

The server deployment is a separate boundary: PostgreSQL volumes and dumps stay
unencrypted at rest and rely on host and backup-storage protection. This decision covers
the on-device ledgers in both clients. Whole-database encryption with SQLCipher keeps the
existing SQL, Room schema and migrations intact instead of rewriting every table or query
around application-level field encryption.

## Decision

- **Desktop always opens SQLCipher.** `LocalStore` opens `fin.db` through
  `rusqlite` `0.44` with the `bundled-sqlcipher` feature (compiled against the system
  OpenSSL; on Windows set `OPENSSL_LIB_DIR` and `OPENSSL_INCLUDE_DIR`). A new database is keyed before any schema or PRAGMA runs, so the file never
  starts with the plaintext `SQLite format 3` header. WAL, foreign keys, sync,
  migrations, the outbox and backup export/restore keep running through the encrypted
  connection.
- **Desktop key custody order** (`apps/fin-desktop/src-tauri/src/local/encryption.rs`):
  1. `FIN_DESKTOP_DB_KEY` (64 hex characters) explicit override. It wins and does not
     write the OS keyring or a key file.
  2. The OS keyring entry `fin-desktop` / `database-key` when the keyring is available.
  3. The per-database `<db>.key` file (for example `fin.db.key`) holding 32 random
     bytes as 64 hex characters, written atomically with mode `0600` on Unix.
- **Desktop custody reconciliation and failures.** When the keyring and the key file both
  exist they must hold the same key; a mismatch returns the typed
  `KeySourceConflict` without modifying either source. An available keyring with no
  entry adopts an existing key file instead of generating a new key, and a keyring write
  failure falls back to the key file. A missing key for an existing encrypted ledger
  returns `MissingDatabaseKey`, a wrong key or unrecognized file returns
  `WrongDatabaseKey`, and an invalid override or key file returns
  `InvalidDatabaseKey`. No path falls back to plaintext and the files are preserved.
- **Desktop plaintext migration is in place and verified.** On first open, a plaintext
  `fin.db` is copied with its WAL/journal to a hidden sibling, exported into a temporary
  SQLCipher database with `ATTACH ... KEY` + `sqlcipher_export`, detached, opened with
  the key and checked with `PRAGMA integrity_check`. Only after that verification are the
  stale plaintext `-wal`/`-shm` sidecars removed and the encrypted copy atomically
  swapped in. Any failure removes the temporary files and preserves the original
  plaintext ledger.
- **Android always opens SQLCipher.** `net.zetetic:sqlcipher-android` `4.21.0` ships
  `libsqlcipher.so` in the APK. A random 32-byte passphrase is generated once and stored
  only inside `EncryptedSharedPreferences` (`fin_secure_db_key`, AES-256-SIV keys,
  AES-256-GCM values, master key AES-256-GCM in the Android Keystore) as 64 lowercase
  hex characters. `DatabaseKeyStore` serialises get-or-create, commits the write and
  verifies the read-back; failures raise a typed `DatabaseKeyException`
  (`Unavailable`, `Missing`, `Malformed`, `NotPersisted`) and never fall back to
  plaintext. Room opens `fin.db` through
  `SupportOpenHelperFactory(passphraseBytes)`.
- **Android plaintext migration preserves Room state.** `FinDatabase.build` loads the
  SQLCipher native library, checks the existing `fin.db` for the 16-byte plaintext
  header and resolves the key before any database open. A plaintext file is opened with
  the raw SQLCipher `SQLiteDatabase` and empty password, `ATTACH`es a temporary
  encrypted file with the passphrase, runs `SELECT sqlcipher_export('encrypted')`,
  preserves `user_version`, detaches, verifies the copy with
  `PRAGMA cipher_integrity_check`, removes stale `-wal`/`-shm` sidecars and
  atomically replaces the original. A failure removes only the temporary file and leaves
  the original intact with a typed `DatabaseEncryptionException.MigrationFailed`; a
  wrong key is `DatabaseEncryptionException.WrongKey` and a missing native library is
  `NativeLibraryUnavailable`. Room schema v3, migrations, WAL, backups and sync
  semantics are unchanged.
- **Key-loss recovery.** There is no recovery key. On desktop, losing every key source
  (keyring entry, `<db>.key` file and any `FIN_DESKTOP_DB_KEY` override) makes the
  encrypted ledger unrecoverable; there is no recovery code or UI key reset yet. On
  Android, if the Keystore-wrapped key is lost or unreadable (app data cleared, Keystore
  reset or invalidated, a device restore without the key), or an encrypted `fin.db`
  exists with no stored key, the database cannot be decrypted and no new key is
  generated over it. The recovery path is restoring a backup exported earlier or
  clearing app data to start a fresh local ledger. Export a backup before changing
  devices, uninstalling or clearing data.
- **Backups stay independent.** Local backups remain versioned JSON documents encrypted
  separately with the optional v2 passphrase envelope (ADR 0008). They never include the
  database key, so restoring a backup on a fresh or cleared install does not need the
  old database key and opening a copied raw `fin.db` does need its key.

## Consequences

- Both local ledgers are unreadable on disk without their key material, and an existing
  plaintext database upgrades transparently on the first open with no schema change.
- Desktop key custody falls back to the OS keyring and then to a `0600` key file; the
  typed errors `KeySourceConflict`, `MissingDatabaseKey`, `WrongDatabaseKey`,
  `InvalidDatabaseKey` and `KeyStorage` are surfaced through the existing store
  errors instead of silently recreating or plaintext-opening the ledger.
- Android key failures are typed before any Room open; the database key is never logged,
  stored in Room or exported in a backup, and there is no user passphrase or biometric
  gate (anyone with an unlocked device and the app's Keystore access can read the
  ledger).
- The desktop `<db>.key` fallback is weaker custody than the OS keyring: key material
  sits on the same disk and is readable by any process running as the same user or by a
  copy of the data directory. `FIN_DESKTOP_DB_KEY` is visible in the process
  environment while set. Both are documented deployment/operations choices.
- SQLCipher adds native dependencies: `rusqlite` `bundled-sqlcipher` compiled against
  system OpenSSL on desktop (Windows builds set `OPENSSL_LIB_DIR`/`OPENSSL_INCLUDE_DIR`)
  and `libsqlcipher.so` bundled in the APK, which adds APK size.
- The Android instrumented plaintext-to-encrypted migration test compiles but has not
  run on a device or emulator; physical-device verification and the signed release
  remain pending (issue #16). JVM tests cover key generation, hex format, persistence,
  typed failures and plaintext-header detection.
- Server PostgreSQL volumes and dumps remain unencrypted at rest; protect the host and
  backup storage. Backups remain plaintext v1 by default unless a passphrase selects
  the v2 envelope.

## Alternatives considered

- **Rely on full-disk encryption only:** protects a powered-off device at the OS level but
  not a copied data directory, an unlocked device, a desktop backup of the app data
  directory or file-level inspection. The ledger is the most sensitive local asset.
- **Application-level field encryption:** would require new encryption plumbing around
  every query, index, Room entity and migration, and would leave metadata and schema
  readable. SQLCipher encrypts the whole database file without changing the data model.
- **Require a user passphrase or biometric unlock:** stronger against an unlocked device,
  but adds password recovery risk and UI flows that do not exist yet; Android already
  wraps a random key with the Keystore and desktop prefers the OS keyring. A user secret
  can be added on top later.
- **Keep local databases plaintext and document the limit:** rejected once the personal
  ledger became the device source of truth; the gap was explicitly tracked as issue #53.

Related: [ADR 0007](0007-local-first-clients.md), [ADR 0008](0008-local-backup-restore.md),
issue #53, issue #16, [`docs/local-first.md`](../local-first.md),
[`apps/fin-desktop/README.md`](../../apps/fin-desktop/README.md),
[`apps/fin-android/README.md`](../../apps/fin-android/README.md).
