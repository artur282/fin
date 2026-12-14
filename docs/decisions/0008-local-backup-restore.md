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

Related: [ADR 0007](0007-local-first-clients.md), issue #42,
[`docs/local-first.md`](../local-first.md),
[`odd/tasks/local-backup-restore.md`](../../odd/tasks/local-backup-restore.md).