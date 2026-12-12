//! The write outbox: one pending mutation per entity and entity id.
//!
//! A local write records the mutation here instead of calling the API. Repeated
//! offline edits coalesce into the open entry, so the queue never contains a
//! chain whose `base_version` values conflict with each other:
//!
//! - an edit of a pending create or update merges into that entry, keeping its
//!   `mutation_id` and `base_version`;
//! - a delete replaces a pending update against the same server version;
//! - a delete of a create the server never saw cancels the entry entirely;
//! - a create is never queued for an entity that already has a pending
//!   mutation, and a pending delete is terminal until it syncs.

use std::str::FromStr;

use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{Map, Value};
use uuid::Uuid;

use super::{canonical_uuid, now_iso, Entity, LocalStore, MutationOp, Result, StoreError};

/// A local write queued for the next push.
#[derive(Debug, Clone, PartialEq)]
pub struct NewMutation {
    pub entity: Entity,
    pub entity_id: String,
    pub op: MutationOp,
    /// The server version the write is based on: 0 for a create.
    pub base_version: i64,
    /// The API payload the server will receive.
    pub payload: Value,
}

/// A queued mutation as the sync worker reads it.
#[derive(Debug, Clone, PartialEq)]
pub struct PendingMutation {
    pub mutation_id: String,
    pub entity: Entity,
    pub entity_id: String,
    pub op: MutationOp,
    pub base_version: i64,
    pub payload: Value,
    pub created_at: String,
    pub updated_at: String,
}

/// What enqueueing a mutation did to the outbox.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EnqueueOutcome {
    /// A mutation is queued under this id; `coalesced` marks an edit that
    /// updated an existing entry instead of adding one.
    Queued {
        mutation_id: String,
        coalesced: bool,
    },
    /// A delete cancelled a create the server never saw, leaving no entry.
    Cancelled { mutation_id: String },
}

impl LocalStore {
    /// Queues a create, update or delete, coalescing with a pending mutation.
    pub fn enqueue(&mut self, mutation: NewMutation) -> Result<EnqueueOutcome> {
        // A delete queued through this API carries no payload: the server
        // derives the tombstone from the row it deletes. The optimistic write
        // path goes through enqueue_in with the tombstoned row instead.
        let mutation = NewMutation {
            payload: payload_for(mutation.op, &mutation.payload),
            ..mutation
        };
        let transaction = self.connection_mut().transaction()?;
        let outcome = enqueue_in(&transaction, &mutation)?;
        transaction.commit()?;
        Ok(outcome)
    }

    /// Number of queued mutations.
    pub fn pending_count(&self) -> Result<i64> {
        Ok(self
            .connection()
            .query_row("SELECT COUNT(*) FROM outbox_mutations", [], |row| {
                row.get(0)
            })?)
    }

    /// Queued mutations in creation order.
    pub fn pending_mutations(&self, limit: u32) -> Result<Vec<PendingMutation>> {
        let mut statement = self.connection().prepare(
            "SELECT mutation_id, entity, entity_id, op, base_version, payload,
                    created_at, updated_at
             FROM outbox_mutations
             ORDER BY created_at ASC, mutation_id ASC
             LIMIT ?1",
        )?;
        let rows = statement.query_map([i64::from(limit)], raw_pending)?;
        let mut pending = Vec::new();
        for row in rows {
            pending.push(row?.into_pending()?);
        }
        Ok(pending)
    }

    /// The single pending mutation for an entity, when one exists.
    pub fn pending_for_entity(
        &self,
        entity: Entity,
        entity_id: &str,
    ) -> Result<Option<PendingMutation>> {
        let entity_id = canonical_uuid(entity_id).map_err(|error| {
            StoreError::InvalidMutation(format!("entity_id is not a UUID: {error}"))
        })?;
        fetch_pending(self.connection(), entity, &entity_id)
    }
}

/// Queues a mutation against an explicit connection.
///
/// The caller owns the transaction boundary: LocalStore::enqueue opens one, and
/// the optimistic write path calls this inside the transaction that also
/// changed the mirror, so a refused mutation rolls the mirror back too.
pub(crate) fn enqueue_in(conn: &Connection, mutation: &NewMutation) -> Result<EnqueueOutcome> {
    let entity_id = canonical_uuid(&mutation.entity_id).map_err(|error| {
        StoreError::InvalidMutation(format!("entity_id is not a UUID: {error}"))
    })?;
    if mutation.base_version < 0 {
        return Err(StoreError::InvalidMutation(format!(
            "base_version must not be negative, got {}",
            mutation.base_version
        )));
    }
    if mutation.op == MutationOp::Create && mutation.base_version != 0 {
        return Err(StoreError::InvalidMutation(format!(
            "create mutations must use base_version 0, got {}",
            mutation.base_version
        )));
    }
    match fetch_pending(conn, mutation.entity, &entity_id)? {
        None => insert_new(conn, mutation, &entity_id),
        Some(pending) => coalesce(conn, pending, mutation),
    }
}

fn insert_new(
    conn: &Connection,
    mutation: &NewMutation,
    entity_id: &str,
) -> Result<EnqueueOutcome> {
    let mutation_id = Uuid::now_v7().to_string();
    let now = now_iso(conn)?;
    conn.execute(
        "INSERT INTO outbox_mutations
            (mutation_id, entity, entity_id, op, base_version, payload, created_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?7)",
        params![
            mutation_id,
            mutation.entity.as_str(),
            entity_id,
            mutation.op.as_str(),
            mutation.base_version,
            serde_json::to_string(&mutation.payload)?,
            now,
        ],
    )?;
    Ok(EnqueueOutcome::Queued {
        mutation_id,
        coalesced: false,
    })
}

fn coalesce(
    conn: &Connection,
    pending: PendingMutation,
    mutation: &NewMutation,
) -> Result<EnqueueOutcome> {
    let now = now_iso(conn)?;
    let queued = |coalesced: bool| EnqueueOutcome::Queued {
        mutation_id: pending.mutation_id.clone(),
        coalesced,
    };
    match (pending.op, mutation.op) {
        (MutationOp::Create, MutationOp::Update) => {
            let payload = merge_payloads(&pending.payload, &mutation.payload);
            update_pending(
                conn,
                &pending.mutation_id,
                MutationOp::Create,
                pending.base_version,
                &payload,
                &now,
            )?;
            Ok(queued(true))
        }
        (MutationOp::Update, MutationOp::Update) => {
            let payload = merge_payloads(&pending.payload, &mutation.payload);
            update_pending(
                conn,
                &pending.mutation_id,
                MutationOp::Update,
                pending.base_version,
                &payload,
                &now,
            )?;
            Ok(queued(true))
        }
        (MutationOp::Update, MutationOp::Delete) => {
            // The public enqueue normalizes a delete payload to an empty
            // object; the optimistic write path passes the tombstoned row.
            update_pending(
                conn,
                &pending.mutation_id,
                MutationOp::Delete,
                pending.base_version,
                &mutation.payload,
                &now,
            )?;
            Ok(queued(true))
        }
        (MutationOp::Create, MutationOp::Delete) => {
            conn.execute(
                "DELETE FROM outbox_mutations WHERE mutation_id = ?1",
                [&pending.mutation_id],
            )?;
            Ok(EnqueueOutcome::Cancelled {
                mutation_id: pending.mutation_id,
            })
        }
        (MutationOp::Delete, MutationOp::Delete) => Ok(queued(true)),
        (_, MutationOp::Create) | (MutationOp::Delete, MutationOp::Update) => {
            Err(StoreError::InvalidMutation(format!(
                "{} {} already has a pending {} mutation",
                mutation.entity.as_str(),
                pending.entity_id,
                pending.op.as_str()
            )))
        }
    }
}

/// The op of the pending mutation for an entity, read inside the caller's
/// transaction so a write can decide whether it coalesces into a create.
pub(crate) fn pending_meta(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
) -> Result<Option<(MutationOp, i64)>> {
    let raw: Option<(String, i64)> = conn
        .query_row(
            "SELECT op, base_version FROM outbox_mutations WHERE entity = ?1 AND entity_id = ?2",
            params![entity.as_str(), entity_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()?;
    raw.map(|(op, base)| Ok((MutationOp::from_str(&op)?, base)))
        .transpose()
}

fn fetch_pending(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
) -> Result<Option<PendingMutation>> {
    let raw = conn
        .query_row(
            "SELECT mutation_id, entity, entity_id, op, base_version, payload,
                    created_at, updated_at
             FROM outbox_mutations
             WHERE entity = ?1 AND entity_id = ?2",
            params![entity.as_str(), entity_id],
            raw_pending,
        )
        .optional()?;
    raw.map(RawPendingMutation::into_pending).transpose()
}

fn update_pending(
    conn: &Connection,
    mutation_id: &str,
    op: MutationOp,
    base_version: i64,
    payload: &Value,
    now: &str,
) -> Result<()> {
    conn.execute(
        "UPDATE outbox_mutations
         SET op = ?2, base_version = ?3, payload = ?4, updated_at = ?5
         WHERE mutation_id = ?1",
        params![
            mutation_id,
            op.as_str(),
            base_version,
            serde_json::to_string(payload)?,
            now,
        ],
    )?;
    Ok(())
}

/// A delete carries an empty payload; the server derives the tombstone.
fn payload_for(op: MutationOp, payload: &Value) -> Value {
    if op == MutationOp::Delete {
        empty_payload()
    } else {
        payload.clone()
    }
}

fn empty_payload() -> Value {
    Value::Object(Map::new())
}

/// Shallow-merges two payload objects, letting the newer value win per key.
///
/// A full snapshot behaves exactly like a replacement; a partial update keeps
/// the fields it does not mention, which is what the API update schemas expect.
fn merge_payloads(existing: &Value, incoming: &Value) -> Value {
    match (existing, incoming) {
        (Value::Object(base), Value::Object(extra)) => {
            let mut merged = base.clone();
            for (key, value) in extra {
                merged.insert(key.clone(), value.clone());
            }
            Value::Object(merged)
        }
        (_, incoming) => incoming.clone(),
    }
}

struct RawPendingMutation {
    mutation_id: String,
    entity: String,
    entity_id: String,
    op: String,
    base_version: i64,
    payload: String,
    created_at: String,
    updated_at: String,
}

impl RawPendingMutation {
    fn into_pending(self) -> Result<PendingMutation> {
        Ok(PendingMutation {
            mutation_id: self.mutation_id,
            entity: Entity::from_str(&self.entity)?,
            entity_id: self.entity_id,
            op: MutationOp::from_str(&self.op)?,
            base_version: self.base_version,
            payload: serde_json::from_str(&self.payload)?,
            created_at: self.created_at,
            updated_at: self.updated_at,
        })
    }
}

fn raw_pending(row: &rusqlite::Row<'_>) -> rusqlite::Result<RawPendingMutation> {
    Ok(RawPendingMutation {
        mutation_id: row.get(0)?,
        entity: row.get(1)?,
        entity_id: row.get(2)?,
        op: row.get(3)?,
        base_version: row.get(4)?,
        payload: row.get(5)?,
        created_at: row.get(6)?,
        updated_at: row.get(7)?,
    })
}
