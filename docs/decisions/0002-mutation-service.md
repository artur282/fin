# ADR 0002 — one mutation service for REST writes and sync

**Date:** 2026-12-11
**Status:** accepted

## Context

Fin has two write surfaces: the REST endpoints used by the web client and the
`/v1/sync/push` endpoint used by offline clients (desktop, Android). If REST routes
write rows directly, every REST mutation must remember to append a change-log row, bump
the version and honour idempotency; a single forgotten call makes a device miss a
change silently.

## Decision

Every create, update and delete goes through `fin_api.mutations.apply_mutation`:

- It validates the payload against the entity's create or update schema.
- It applies cross-entity rules (account and category ownership, currency match,
  category parent rules, account currency immutability with transactions).
- It performs optimistic concurrency with `SELECT ... FOR UPDATE` on `version`.
- It appends exactly one `changes` row and stores the canonical payload.
- It is idempotent by `(user_id, mutation_id)`, so a retried sync mutation returns the
  previous result instead of applying twice.

REST routes are thin adapters: they read the current version, call the same service and
commit. `Idempotency-Key` on a REST create maps to `mutation_id`. Sync push wraps each
mutation in a savepoint so one conflict does not roll back the rest of the batch.

## Consequences

- Pull reflects every write regardless of origin; the two-client proof exercises the
  same path the web client uses.
- Version and change-log invariants live in one place and are tested once.
- A new entity needs an `EntitySpec` (model, schemas, prepare hook, serializer) rather
  than a new write path.
- Slightly more indirection for simple CRUD, accepted for auditability.

## Alternatives considered

- ORM event listeners to append changes: implicit, hard to test, and does not cover
  idempotency or conflict semantics.
- Sync-only change log with REST broadcasting separately: two write paths that drift.
