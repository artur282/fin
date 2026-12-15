# ADR 0008 — local backup and restore

**Date:** 2026-12-14
**Status:** accepted

## Context

A local profile is the source of truth on the device, but the only full export lived on
the server. The local-first guide told users to keep a device backup without giving them
a way to create or restore one. A lost device, a cleared app data directory or a
destructive **Use server data** action could therefore destroy the ledger with no
recovery path.

## Decision

- **Local backup is a device feature.** A local profile exports a UTF-8 JSON document
  named `fin-backup-YYYY-MM-DD.json` with `app: "fin"`, `kind: "fin-local-backup"`,
  `schema_version: 1`, `exported_at`, `app_version`, the profile base currency and the
  six financial entity arrays. It reuses the server entity projection in snake_case and
  contains no tokens, tombstones or `user` object.
- **The file is portable.** Version fields are normalized to at least 1, `rollover` is a
  boolean, UUIDs are canonical and timestamps are ISO-8601. Android and desktop restore
  the same document.
- **Restore is explicit and atomic.** The client validates the whole document before it
  touches the ledger, shows the entity counts and requires a destructive confirmation.
  One transaction replaces accounts, categories, transactions, subscriptions, budgets
  and goals. A failure leaves the existing ledger, outbox, profile, sync cursor and
  conflicts unchanged.
- **Restore clears and re-enqueues sync state.** The outbox, conflicts and cursor are
  cleared, then one create mutation per restored row is queued so a later connection to
  an empty server uploads the restored ledger. The device profile id stays
  device-specific; the backup base currency is adopted.
- **Only local profiles can restore.** Server profiles keep the server export and sync
  contract. The browser build has no local profile and is unchanged.
- **The file is capped at 10 MiB and is plaintext.** Encryption at rest is a separate
  feature.

## Consequences

- A local-only user can move a ledger between Android and desktop without a server.
- The backup file is sensitive financial data in plaintext. The UI and guide must say so;
  the file must not be committed or logged.
- Restore is replace-only. There is no merge or partial import in this slice.
- Re-enqueued creates keep the connect-to-empty-server upload path working, at the cost
  of an outbox sized by the restored ledger.
- The existing destructive **Use server data** flow offers an **Export backup** action
  before it replaces the local ledger.
- Server `GET /v1/export`, the sync protocol and the server-profile behavior are
  unchanged.

## Amendment (2026-12-14): encrypted v2 backup envelope

The plaintext v1 document above remains supported and is still the default when the
export passphrase is empty. The following additions are optional and backward
compatible:

- **Portable v2 envelope.** Exporting with a passphrase writes
  `{kind: "fin-local-backup", schema_version: 2, encryption: {alg: "AES-256-GCM", kdf:
  "PBKDF2-HMAC-SHA256", iterations: 600000, salt, nonce}, ciphertext}`. The PBKDF2 key
  uses the UTF-8 passphrase, a 16-byte random salt, 600000 iterations and 32 output
  bytes; AES-256-GCM uses a 12-byte random nonce and the UTF-8 AAD
  `fin-local-backup:v2`; standard padded base64 wraps the salt, nonce and
  `ciphertext||tag`. The plaintext inside is the exact v1 JSON document. Android and
  desktop share the same fixed test vector and byte format.
- **Strict validation, typed failures.** The envelope is validated before decryption
  (kind, schema version 2, algorithm, KDF, iteration count, salt/nonce lengths,
  non-empty ciphertext) and the inner v1 document then runs the existing validator. A
  wrong passphrase or tampered ciphertext is a typed wrong-passphrase error
  (`The passphrase is wrong or the backup file is corrupted`) and never touches the
  ledger; a v2 file imported without a passphrase is a typed needs-passphrase error.
  A v1 import ignores an unused passphrase.
- **Cap and safety.** The 10 MiB cap applies to the input file, the plaintext document
  and the encrypted output. The passphrase is never stored on the device or in the
  backup and cannot be recovered; losing it makes the backup unrecoverable, and the UI
  says so. Desktop export reads the ledger in one transaction (so large ledgers export
  consistently), validates the profile before parsing and matches Android's
  version/name validation.
- **fx_rates and restore hardening.** Backups include an optional `fx_rates` array;
  older files without it restore with no rates. Restore validates archived account
  state, re-enqueues categories parent-first, queues restored archived accounts with
  `archived: true`, and keeps every row untouched on rejection. Only local profiles
  export/restore; server profiles keep the server export. Database encryption at rest
  remains separate follow-up work (#53).

## Amendment (2026-12-15): database encryption is separate from backups

Local Room/SQLite ledgers are now SQLCipher-encrypted at rest
([ADR 0010](0010-database-encryption-at-rest.md)). The backup format, v2 envelope and
10 MiB cap are unchanged, and a backup never contains the database encryption key:
restoring an exported backup on a fresh or cleared install does not need the old database
key, while opening a copied raw `fin.db` requires its desktop key source or the Android
Keystore-wrapped key. On Android, losing the Keystore-wrapped key makes the existing
encrypted database unreadable; clear app data or install fresh, then restore the backup.
Export a backup before changing devices or clearing app data. This supersedes the earlier
note that database encryption remained follow-up #53.

Related: [ADR 0007](0007-local-first-clients.md), issue #42, issue #46,
[`docs/local-first.md`](../local-first.md),
[`odd/tasks/local-backup-restore.md`](../../odd/tasks/local-backup-restore.md).