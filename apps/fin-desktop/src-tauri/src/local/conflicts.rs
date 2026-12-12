//! Conflicts: mutations the server refused.
//!
//! A refused mutation leaves the outbox exactly like an applied one, but the
//! write it carried exists only here until the conflict UI resolves it. The
//! record keeps the mutation as it was queued plus whatever the server
//! reported: its version, its payload and a short reason.
//!
//! `server_version` and `server_payload` are nullable because an integrity
//! conflict (a duplicate external id, for example) has no row to point at, and
//! `resolved_at` is null until a resolution is recorded. The pending list is
//! ordered by `created_at` so the oldest conflict surfaces first.

use std::str::FromStr;

use rusqlite::{params, Connection};
use serde_json::Value;

use super::{canonical_uuid, now_iso, Entity, LocalStore, MutationOp, Result, StoreError};

/// A refused mutation as the conflict UI reads it.
#[derive(Debug, Clone, PartialEq)]
pub struct Conflict {
    pub mutation_id: String,
    pub entity: Entity,
    pub entity_id: String,
    pub op: MutationOp,
    pub base_version: i64,
    pub server_version: Option<i64>,
    pub server_payload: Option<Value>,
    pub reason: String,
    pub created_at: String,
    pub resolved_at: Option<String>,
}

impl LocalStore {
    /// Number of unresolved conflicts.
    pub fn conflict_count(&self) -> Result<i64> {
        Ok(self.connection().query_row(
            "SELECT COUNT(*) FROM conflicts WHERE resolved_at IS NULL",
            [],
            |row| row.get(0),
        )?)
    }

    /// Unresolved conflicts, oldest first.
    pub fn conflicts(&self, limit: u32) -> Result<Vec<Conflict>> {
        let mut statement = self.connection().prepare(
            "SELECT mutation_id, entity, entity_id, op, base_version, server_version,
                    server_payload, reason, created_at, resolved_at
             FROM conflicts
             WHERE resolved_at IS NULL
             ORDER BY created_at ASC, mutation_id ASC
             LIMIT ?1",
        )?;
        let rows = statement.query_map([i64::from(limit)], raw_conflict)?;
        let mut conflicts = Vec::new();
        for row in rows {
            conflicts.push(row?.into_conflict()?);
        }
        Ok(conflicts)
    }

    /// Marks a conflict resolved; false when it is unknown or already resolved.
    pub fn resolve_conflict(&mut self, mutation_id: &str) -> Result<bool> {
        let mutation_id = canonical_uuid(mutation_id).map_err(|error| {
            StoreError::InvalidMutation(format!("mutation_id is not a UUID: {error}"))
        })?;
        let now = now_iso(self.connection())?;
        let changed = self.connection().execute(
            "UPDATE conflicts SET resolved_at = ?2
             WHERE mutation_id = ?1 AND resolved_at IS NULL",
            params![mutation_id, now],
        )?;
        Ok(changed > 0)
    }
}

/// Records one conflict; the caller owns the transaction.
pub(crate) fn insert_conflict(conn: &Connection, conflict: &Conflict) -> Result<()> {
    conn.execute(
        "INSERT INTO conflicts
            (mutation_id, entity, entity_id, op, base_version, server_version,
             server_payload, reason, created_at, resolved_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
        params![
            conflict.mutation_id,
            conflict.entity.as_str(),
            conflict.entity_id,
            conflict.op.as_str(),
            conflict.base_version,
            conflict.server_version,
            conflict
                .server_payload
                .as_ref()
                .map(serde_json::to_string)
                .transpose()?,
            conflict.reason,
            conflict.created_at,
            conflict.resolved_at,
        ],
    )?;
    Ok(())
}

struct RawConflict {
    mutation_id: String,
    entity: String,
    entity_id: String,
    op: String,
    base_version: i64,
    server_version: Option<i64>,
    server_payload: Option<String>,
    reason: String,
    created_at: String,
    resolved_at: Option<String>,
}

impl RawConflict {
    fn into_conflict(self) -> Result<Conflict> {
        Ok(Conflict {
            mutation_id: self.mutation_id,
            entity: Entity::from_str(&self.entity)?,
            entity_id: self.entity_id,
            op: MutationOp::from_str(&self.op)?,
            base_version: self.base_version,
            server_version: self.server_version,
            server_payload: self
                .server_payload
                .as_deref()
                .map(serde_json::from_str)
                .transpose()?,
            reason: self.reason,
            created_at: self.created_at,
            resolved_at: self.resolved_at,
        })
    }
}

fn raw_conflict(row: &rusqlite::Row<'_>) -> rusqlite::Result<RawConflict> {
    Ok(RawConflict {
        mutation_id: row.get(0)?,
        entity: row.get(1)?,
        entity_id: row.get(2)?,
        op: row.get(3)?,
        base_version: row.get(4)?,
        server_version: row.get(5)?,
        server_payload: row.get(6)?,
        reason: row.get(7)?,
        created_at: row.get(8)?,
        resolved_at: row.get(9)?,
    })
}
