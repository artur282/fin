//! Replacing the whole mirror from one bootstrap response.
//!
//! Bootstrap is the only sync operation that discards local state, so it runs
//! only while the outbox is empty: a queued mutation is a write based on the
//! versions that are about to disappear. The replacement happens in one
//! transaction, inserts entities in foreign-key order and records
//! `bootstrapped_at` together with the server cursor, so a failure leaves the
//! previous mirror and the cursor exactly as they were.
//!
//! Rows are inserted through the same `apply_change` path the pull batches use,
//! so a bootstrap row and a pulled row can never end up stored differently.

use std::collections::HashSet;

use rusqlite::{Connection, OptionalExtension};
use serde_json::Value;

use super::apply::apply_change;
use super::{
    canonical_uuid, ensure_sync_state, now_iso, Entity, LocalStore, MutationOp, RemoteChange,
    Result, StoreError,
};

/// One bootstrap payload: a row array per entity plus the server cursor.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct BootstrapSnapshot {
    pub accounts: Vec<Value>,
    pub categories: Vec<Value>,
    pub transactions: Vec<Value>,
    pub subscriptions: Vec<Value>,
    pub budgets: Vec<Value>,
    pub goals: Vec<Value>,
    pub fx_rates: Vec<Value>,
    /// The server cursor the snapshot is consistent with.
    pub last_seq: i64,
}

impl LocalStore {
    /// Reports whether a bootstrap has ever been applied.
    pub fn bootstrap_done(&self) -> Result<bool> {
        let marker: Option<Option<String>> = self
            .connection()
            .query_row(
                "SELECT bootstrapped_at FROM sync_state WHERE id = 1",
                [],
                |row| row.get(0),
            )
            .optional()?;
        Ok(marker.flatten().is_some())
    }

    /// Replaces the whole mirror with a bootstrap snapshot.
    ///
    /// Fails with [`StoreError::InvalidBootstrap`] while any mutation is queued
    /// and leaves every row, the cursor and `bootstrapped_at` untouched.
    pub fn replace_from_bootstrap(&mut self, snapshot: &BootstrapSnapshot) -> Result<()> {
        let transaction = self.connection_mut().transaction()?;
        replace_snapshot_in(&transaction, snapshot)?;
        transaction.commit()?;
        Ok(())
    }
}

/// Replaces the mirror inside the caller's transaction.
///
/// The profile bootstrap and the server-adoption path call this through their
/// own transaction so replacing the mirror and flipping the profile commit
/// together: a failure leaves every local row and the profile untouched.
pub(crate) fn replace_snapshot_in(conn: &Connection, snapshot: &BootstrapSnapshot) -> Result<()> {
    if snapshot.last_seq < 0 {
        return Err(StoreError::InvalidPayload(format!(
            "the bootstrap last_seq must not be negative, got {}",
            snapshot.last_seq
        )));
    }
    let pending: i64 = conn.query_row("SELECT COUNT(*) FROM outbox_mutations", [], |row| {
        row.get(0)
    })?;
    if pending > 0 {
        return Err(StoreError::InvalidBootstrap { pending });
    }
    ensure_sync_state(conn)?;
    clear_mirror(conn)?;

    let now = now_iso(conn)?;
    let mut seq = 0_i64;
    for (entity, rows) in [
        (Entity::Account, &snapshot.accounts),
        (Entity::Category, &snapshot.categories),
        (Entity::Transaction, &snapshot.transactions),
        (Entity::Subscription, &snapshot.subscriptions),
        (Entity::Budget, &snapshot.budgets),
        (Entity::Goal, &snapshot.goals),
        (Entity::FxRate, &snapshot.fx_rates),
    ] {
        if entity == Entity::Category {
            let ordered = order_categories(rows)?;
            apply_rows(conn, entity, &ordered, &mut seq, &now)?;
        } else {
            apply_rows(conn, entity, rows, &mut seq, &now)?;
        }
    }

    conn.execute(
        "UPDATE sync_state
         SET last_seq = ?1, bootstrapped_at = ?2, updated_at = ?2
         WHERE id = 1",
        rusqlite::params![snapshot.last_seq, now],
    )?;
    Ok(())
}

pub(crate) fn clear_mirror(conn: &Connection) -> Result<()> {
    conn.execute_batch(
        "DELETE FROM transactions;
         DELETE FROM subscriptions;
         DELETE FROM budgets;
         DELETE FROM goals;
         DELETE FROM fx_rates;
         DELETE FROM accounts;
         DELETE FROM categories;",
    )?;
    Ok(())
}

fn apply_rows(
    conn: &Connection,
    entity: Entity,
    rows: &[Value],
    seq: &mut i64,
    now: &str,
) -> Result<()> {
    for payload in rows {
        *seq += 1;
        let change = change_from(entity, payload, *seq)?;
        apply_change(conn, &change, now)?;
    }
    Ok(())
}

fn change_from(entity: Entity, payload: &Value, seq: i64) -> Result<RemoteChange> {
    let entity_id = payload.get("id").and_then(Value::as_str).ok_or_else(|| {
        StoreError::InvalidPayload(format!("a bootstrap {} row has no id", entity.as_str()))
    })?;
    let version = payload
        .get("version")
        .and_then(Value::as_i64)
        .ok_or_else(|| {
            StoreError::InvalidPayload(format!(
                "the bootstrap {} row {entity_id} has no version",
                entity.as_str()
            ))
        })?;
    Ok(RemoteChange {
        seq,
        entity,
        entity_id: entity_id.to_string(),
        op: MutationOp::Create,
        version,
        payload: payload.clone(),
    })
}

/// Orders categories parent-first, keeping the server order otherwise.
///
/// The API lists categories by creation time, which normally places a parent
/// before its children, but the foreign key must never depend on that. A row
/// whose parent is missing from the snapshot cannot be inserted, so that case
/// fails the whole bootstrap.
pub(crate) fn order_categories(rows: &[Value]) -> Result<Vec<Value>> {
    let mut remaining = Vec::with_capacity(rows.len());
    for row in rows {
        let id = row.get("id").and_then(Value::as_str).ok_or_else(|| {
            StoreError::InvalidPayload("a bootstrap category row has no id".to_string())
        })?;
        canonical_uuid(id).map_err(|error| {
            StoreError::InvalidPayload(format!("a bootstrap category id is not a UUID: {error}"))
        })?;
        remaining.push(row.clone());
    }

    let mut ordered = Vec::with_capacity(remaining.len());
    let mut placed: HashSet<String> = HashSet::new();
    while !remaining.is_empty() {
        let mut progressed = false;
        let mut index = 0;
        while index < remaining.len() {
            let parent = remaining[index]
                .get("parent_id")
                .and_then(Value::as_str)
                .map(str::to_string);
            let ready = match parent {
                Some(parent) => placed.contains(&parent),
                None => true,
            };
            if !ready {
                index += 1;
                continue;
            }
            let row = remaining.remove(index);
            if let Some(id) = row.get("id").and_then(Value::as_str) {
                placed.insert(id.to_string());
            }
            ordered.push(row);
            progressed = true;
        }
        if !progressed {
            return Err(StoreError::InvalidPayload(
                "the bootstrap categories have a parent that is missing or a parent cycle"
                    .to_string(),
            ));
        }
    }
    Ok(ordered)
}
