//! Applying a push response to the outbox and the mirror.
//!
//! One response is applied in one transaction:
//!
//! - an applied mutation leaves the outbox and the mirror row of the same
//!   entity moves to the version the server produced. The server is
//!   authoritative, but the version only advances: a response that arrives
//!   after a newer pull cannot rewind a row. The response carries no payload,
//!   so the row keeps the data it holds at that version — the local write that
//!   produced the mutation, or the previous pull — and the server change at
//!   the same version is a replay rather than a newer version;
//! - a refused mutation leaves the outbox and lands in `conflicts` with the
//!   server version, payload and reason the UI needs;
//! - a mutation id the outbox does not hold, or one whose entity id differs
//!   from the queued row, fails the whole call. A mismatched response never
//!   silently drops a queued write, and a failure leaves the outbox, the mirror
//!   and the conflict list untouched.

use std::str::FromStr;

use rusqlite::{params, Connection, OptionalExtension};
use serde_json::Value;

use super::conflicts::{insert_conflict, Conflict};
use super::{canonical_uuid, now_iso, Entity, LocalStore, MutationOp, Result, StoreError};

/// A mutation the server applied.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppliedPush {
    pub mutation_id: String,
    /// The entity id the server echoed back; it must match the queued row.
    pub entity_id: String,
    /// The server version the mutation produced.
    pub version: i64,
}

/// A mutation the server refused.
#[derive(Debug, Clone, PartialEq)]
pub struct PushConflict {
    pub mutation_id: String,
    pub server_version: Option<i64>,
    pub server_payload: Option<Value>,
    pub reason: String,
}

/// What applying a push response changed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PushOutcome {
    pub applied: usize,
    pub conflicts: usize,
}

impl LocalStore {
    /// Applies one push response in a single transaction.
    pub fn apply_push_result(
        &mut self,
        applied: &[AppliedPush],
        conflicts: &[PushConflict],
    ) -> Result<PushOutcome> {
        let transaction = self.connection_mut().transaction()?;
        let now = now_iso(&transaction)?;
        for entry in applied {
            apply_applied(&transaction, entry)?;
        }
        for entry in conflicts {
            apply_conflict(&transaction, entry, &now)?;
        }
        transaction.commit()?;
        Ok(PushOutcome {
            applied: applied.len(),
            conflicts: conflicts.len(),
        })
    }
}

fn apply_applied(conn: &Connection, entry: &AppliedPush) -> Result<()> {
    if entry.version < 1 {
        return Err(StoreError::InvalidPayload(format!(
            "an applied mutation needs a version of at least 1, got {}",
            entry.version
        )));
    }
    let (_, queued) = take_queued(conn, &entry.mutation_id)?;
    let entity_id = canonical_uuid(&entry.entity_id)
        .map_err(|error| StoreError::InvalidPayload(format!("entity_id is not a UUID: {error}")))?;
    if entity_id != queued.entity_id {
        return Err(StoreError::InvalidMutation(format!(
            "the server applied {} {} but the outbox queued {}",
            queued.entity.as_str(),
            entity_id,
            queued.entity_id
        )));
    }
    let sql = format!(
        "UPDATE {} SET version = ?2 WHERE id = ?1 AND version < ?2",
        queued.entity.table()
    );
    conn.execute(&sql, params![queued.entity_id, entry.version])?;
    Ok(())
}

fn apply_conflict(conn: &Connection, entry: &PushConflict, now: &str) -> Result<()> {
    if entry.reason.trim().is_empty() {
        return Err(StoreError::InvalidPayload(
            "a conflict must carry a reason".to_string(),
        ));
    }
    if let Some(version) = entry.server_version {
        if version < 1 {
            return Err(StoreError::InvalidPayload(format!(
                "a conflict server_version must be at least 1, got {version}"
            )));
        }
    }
    let (mutation_id, queued) = take_queued(conn, &entry.mutation_id)?;
    insert_conflict(
        conn,
        &Conflict {
            mutation_id,
            entity: queued.entity,
            entity_id: queued.entity_id,
            op: queued.op,
            base_version: queued.base_version,
            server_version: entry.server_version,
            server_payload: entry.server_payload.clone(),
            reason: entry.reason.clone(),
            created_at: now.to_string(),
            resolved_at: None,
        },
    )
}

/// Removes one outbox row and returns its canonical id and queued fields.
fn take_queued(conn: &Connection, mutation_id: &str) -> Result<(String, QueuedMutation)> {
    let mutation_id = canonical_uuid(mutation_id).map_err(|error| {
        StoreError::InvalidMutation(format!("mutation_id is not a UUID: {error}"))
    })?;
    let queued = fetch_queued(conn, &mutation_id)?
        .ok_or_else(|| StoreError::UnknownMutation(mutation_id.clone()))?;
    conn.execute(
        "DELETE FROM outbox_mutations WHERE mutation_id = ?1",
        [&mutation_id],
    )?;
    Ok((mutation_id, queued))
}

struct QueuedMutation {
    entity: Entity,
    entity_id: String,
    op: MutationOp,
    base_version: i64,
}

fn fetch_queued(conn: &Connection, mutation_id: &str) -> Result<Option<QueuedMutation>> {
    let raw = conn
        .query_row(
            "SELECT entity, entity_id, op, base_version
             FROM outbox_mutations
             WHERE mutation_id = ?1",
            [mutation_id],
            |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, i64>(3)?,
                ))
            },
        )
        .optional()?;
    raw.map(|(entity, entity_id, op, base_version)| {
        Ok(QueuedMutation {
            entity: Entity::from_str(&entity)?,
            entity_id,
            op: MutationOp::from_str(&op)?,
            base_version,
        })
    })
    .transpose()
}
