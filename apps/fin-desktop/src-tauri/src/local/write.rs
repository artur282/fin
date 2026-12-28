//! Optimistic local writes.
//!
//! One write applies the change a pull would apply and queues the matching
//! mutation in the same SQLite transaction, so the mirror and the outbox never
//! disagree: a payload the mirror rejects, or a mutation the outbox refuses,
//! rolls the whole write back.
//!
//! The optimistic version is the version the row already carries plus one, and
//! a create starts at 1. A later pull at the same version still wins, because
//! the mirror applies an equal version with the server payload.
//!
//! The outbox payload is the API projection of the write: the fields the server
//! validates, without the mirror-managed keys (`id`, `version` and the
//! timestamps). A delete carries the tombstoned row because the server ignores
//! a delete payload.

use rusqlite::Connection;
use serde_json::{Map, Value};

use super::apply::apply_change;
use super::backup::{is_currency, is_date};
use super::outbox::{enqueue_in, pending_meta, EnqueueOutcome, NewMutation};
use super::{
    canonical_uuid, entity_json_in, now_iso, Entity, LocalStore, MutationOp, RemoteChange, Result,
    StoreError,
};

/// The keys the mirror owns: a mutation never sends them to the server.
const MIRROR_KEYS: [&str; 5] = ["id", "version", "created_at", "updated_at", "deleted_at"];

/// A local write is not a server change; the apply path only checks that the
/// sequence is not negative and nothing records it.
const LOCAL_SEQ: i64 = 0;

/// One optimistic write the command layer asks the store for.
#[derive(Debug, Clone, PartialEq)]
pub struct LocalWriteRequest {
    pub entity: Entity,
    pub op: MutationOp,
    /// The canonical id the mirror row is keyed by.
    pub entity_id: String,
    /// The document to write: a create payload, a partial edit, or an empty
    /// object for a delete.
    pub payload: Value,
}

/// What one optimistic write produced.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalWrite {
    pub entity_id: String,
    pub mutation_id: String,
    /// The optimistic version the mirror row now carries.
    pub version: i64,
}

impl LocalStore {
    /// Applies one optimistic mirror change and queues its mutation atomically.
    ///
    /// A create inserts the row at version 1; an update or a delete advances
    /// the active row by one version. The mutation coalesces with a pending one
    /// exactly like [`LocalStore::enqueue`], so two offline edits share one
    /// mutation id and a delete of an unsynced create cancels the entry.
    pub fn apply_local_write(&mut self, request: LocalWriteRequest) -> Result<LocalWrite> {
        let entity_id = canonical_uuid(&request.entity_id).map_err(|error| {
            StoreError::InvalidPayload(format!("entity_id is not a UUID: {error}"))
        })?;
        if !request.payload.is_object() {
            return Err(StoreError::InvalidPayload(
                "the write payload must be a JSON object".to_string(),
            ));
        }

        let transaction = self.connection_mut().transaction()?;
        let now = now_iso(&transaction)?;
        let write = write_in(
            &transaction,
            request.entity,
            request.op,
            &entity_id,
            &request.payload,
            &now,
        )?;
        transaction.commit()?;
        Ok(write)
    }
}

/// One write against an explicit connection, so the profile bootstrap can
/// seed several rows inside a single transaction.
pub(crate) fn write_in(
    conn: &Connection,
    entity: Entity,
    op: MutationOp,
    entity_id: &str,
    payload: &Value,
    now: &str,
) -> Result<LocalWrite> {
    let row = entity_json_in(conn, entity, entity_id)?;
    match op {
        MutationOp::Create => create_in(conn, entity, entity_id, payload, row.as_ref(), now),
        MutationOp::Update => update_in(conn, entity, entity_id, payload, row.as_ref(), now),
        MutationOp::Delete => delete_in(conn, entity, entity_id, row.as_ref(), now),
    }
}

fn create_in(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
    payload: &Value,
    row: Option<&Value>,
    now: &str,
) -> Result<LocalWrite> {
    if row.is_some() {
        return Err(StoreError::InvalidMutation(format!(
            "{} {entity_id} already exists; update it instead",
            entity.as_str()
        )));
    }

    let mut document = object(payload)?.clone();
    if document
        .get("deleted_at")
        .is_some_and(|value| !value.is_null())
    {
        return Err(StoreError::InvalidPayload(
            "a create payload cannot set deleted_at".to_string(),
        ));
    }
    document.insert("id".to_string(), Value::String(entity_id.to_string()));
    document.insert("version".to_string(), Value::from(1));
    stamp(&mut document, "created_at", now);
    stamp(&mut document, "updated_at", now);
    validate_write_document(entity, &document)?;
    let document = Value::Object(document);
    let queued = outbox_payload(entity, &document, MutationOp::Create);

    let change = local_change(entity, entity_id, MutationOp::Create, 1, document);
    apply_change(conn, &change, now)?;
    let outcome = enqueue_in(
        conn,
        &NewMutation {
            entity,
            entity_id: entity_id.to_string(),
            op: MutationOp::Create,
            base_version: 0,
            payload: queued,
        },
    )?;
    Ok(finish(entity_id, 1, outcome))
}

fn update_in(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
    payload: &Value,
    row: Option<&Value>,
    now: &str,
) -> Result<LocalWrite> {
    let mut document = active_row(entity, entity_id, row)?.clone();
    normalize_row(&mut document);
    let patch = object(payload)?;
    let base_version = version_of(&document)?;
    let version = optimistic_version(conn, entity, entity_id, base_version)?;
    if entity == Entity::Account
        && patch.contains_key("archived_at")
        && matches!(
            pending_meta(conn, entity, entity_id)?,
            Some((MutationOp::Create, _))
        )
    {
        return Err(StoreError::InvalidPayload(
            "sync the new account before archiving it".to_string(),
        ));
    }

    for (key, value) in patch {
        match key.as_str() {
            "id" | "version" | "created_at" | "updated_at" => continue,
            "deleted_at" if value.is_null() => continue,
            "deleted_at" => {
                return Err(StoreError::InvalidPayload(
                    "an update cannot delete a row; use a delete".to_string(),
                ))
            }
            _ => {
                document.insert(key.clone(), value.clone());
            }
        }
    }
    validate_write_document(entity, &document)?;
    document.insert("version".to_string(), Value::from(version));
    document.insert("updated_at".to_string(), Value::String(now.to_string()));
    let queued = outbox_payload(entity, &Value::Object(patch.clone()), MutationOp::Update);

    let change = local_change(
        entity,
        entity_id,
        MutationOp::Update,
        version,
        Value::Object(document),
    );
    apply_change(conn, &change, now)?;
    let outcome = enqueue_in(
        conn,
        &NewMutation {
            entity,
            entity_id: entity_id.to_string(),
            op: MutationOp::Update,
            base_version,
            payload: queued,
        },
    )?;
    Ok(finish(entity_id, version, outcome))
}

fn delete_in(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
    row: Option<&Value>,
    now: &str,
) -> Result<LocalWrite> {
    let mut document = active_row(entity, entity_id, row)?.clone();
    normalize_row(&mut document);
    let base_version = version_of(&document)?;
    let version = optimistic_version(conn, entity, entity_id, base_version)?;
    document.insert("version".to_string(), Value::from(version));
    document.insert("deleted_at".to_string(), Value::String(now.to_string()));
    let tombstone = Value::Object(document);

    let change = local_change(
        entity,
        entity_id,
        MutationOp::Delete,
        version,
        tombstone.clone(),
    );
    apply_change(conn, &change, now)?;
    let outcome = enqueue_in(
        conn,
        &NewMutation {
            entity,
            entity_id: entity_id.to_string(),
            op: MutationOp::Delete,
            base_version,
            payload: tombstone,
        },
    )?;
    Ok(finish(entity_id, version, outcome))
}

/// Per-entity payload checks the generic constraints alone cannot express.
///
/// The final merged document is validated for both a create and a partial
/// update, so an update that changes only one side of a pair still rejects an
/// effective `from_currency == to_currency` while the outbox keeps carrying
/// only the fields the caller set.
fn validate_write_document(entity: Entity, document: &Map<String, Value>) -> Result<()> {
    match entity {
        Entity::FxRate => validate_fx_rate_document(document),
        _ => Ok(()),
    }
}

fn validate_fx_rate_document(document: &Map<String, Value>) -> Result<()> {
    let from = fx_rate_currency(document, "from_currency")?;
    let to = fx_rate_currency(document, "to_currency")?;
    if from == to {
        return Err(StoreError::InvalidPayload(
            "from_currency and to_currency must differ".to_string(),
        ));
    }
    match document.get("rate_date") {
        Some(Value::String(value)) if is_date(value) => {}
        Some(Value::String(value)) => {
            return Err(StoreError::InvalidPayload(format!(
                "rate_date must be a YYYY-MM-DD date, got \"{value}\""
            )))
        }
        Some(_) => {
            return Err(StoreError::InvalidPayload(
                "rate_date must be a YYYY-MM-DD date".to_string(),
            ))
        }
        None => {
            return Err(StoreError::InvalidPayload(
                "rate_date is required".to_string(),
            ))
        }
    }
    match document.get("rate_micros") {
        Some(Value::Number(number)) => match number.as_i64() {
            Some(value) if value > 0 => {}
            Some(_) => {
                return Err(StoreError::InvalidPayload(
                    "rate_micros must be greater than zero".to_string(),
                ))
            }
            None => {
                return Err(StoreError::InvalidPayload(
                    "rate_micros must be a signed 64-bit integer".to_string(),
                ))
            }
        },
        Some(_) => {
            return Err(StoreError::InvalidPayload(
                "rate_micros must be a positive integer".to_string(),
            ))
        }
        None => {
            return Err(StoreError::InvalidPayload(
                "rate_micros is required".to_string(),
            ))
        }
    }
    match document.get("source") {
        None | Some(Value::Null) => {}
        Some(Value::String(value)) if !value.is_empty() && value.chars().count() <= 40 => {}
        Some(Value::String(_)) => {
            return Err(StoreError::InvalidPayload(
                "source must be 1-40 characters".to_string(),
            ))
        }
        Some(_) => {
            return Err(StoreError::InvalidPayload(
                "source must be a string".to_string(),
            ))
        }
    }
    Ok(())
}

fn fx_rate_currency(document: &Map<String, Value>, key: &str) -> Result<String> {
    match document.get(key) {
        Some(Value::String(value)) if is_currency(value) => Ok(value.clone()),
        Some(Value::String(value)) => Err(StoreError::InvalidPayload(format!(
            "{key} must be a 3-10 character uppercase code, got \"{value}\""
        ))),
        Some(_) => Err(StoreError::InvalidPayload(format!(
            "{key} must be a 3-10 character uppercase currency code"
        ))),
        None => Err(StoreError::InvalidPayload(format!("{key} is required"))),
    }
}

/// The optimistic version a local edit should carry.
///
/// The server assigns exactly one version per applied mutation, so while a
/// mutation is pending every edit keeps the mirror at the version that mutation
/// will produce: 1 for a coalesced create (base 0), otherwise base + 1. Without
/// the clamp a second edit would leave the mirror above the server version and
/// the next edit would queue an overshooting base_version.
fn optimistic_version(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
    row_version: i64,
) -> Result<i64> {
    Ok(match pending_meta(conn, entity, entity_id)? {
        Some((MutationOp::Create, _)) => 1,
        Some((_, base_version)) => base_version + 1,
        None => row_version + 1,
    })
}

/// The row an update or a delete targets: it must exist and not be tombstoned.
fn active_row<'a>(
    entity: Entity,
    entity_id: &str,
    row: Option<&'a Value>,
) -> Result<&'a Map<String, Value>> {
    let document = row
        .ok_or_else(|| missing_row(entity, entity_id))?
        .as_object()
        .ok_or_else(|| {
            StoreError::InvalidPayload("the mirror row is not a JSON object".to_string())
        })?;
    if document
        .get("deleted_at")
        .is_some_and(|value| !value.is_null())
    {
        return Err(missing_row(entity, entity_id));
    }
    Ok(document)
}

fn missing_row(entity: Entity, entity_id: &str) -> StoreError {
    StoreError::MissingRow {
        entity: entity.as_str().to_string(),
        entity_id: entity_id.to_string(),
    }
}

fn version_of(document: &Map<String, Value>) -> Result<i64> {
    document
        .get("version")
        .and_then(Value::as_i64)
        .filter(|version| *version >= 1)
        .ok_or_else(|| StoreError::InvalidPayload("the mirror row carries no version".to_string()))
}

fn object(payload: &Value) -> Result<&Map<String, Value>> {
    payload.as_object().ok_or_else(|| {
        StoreError::InvalidPayload("the write payload must be a JSON object".to_string())
    })
}

/// The mirror stores a boolean as 0/1; the change payload spells it out.
fn normalize_row(document: &mut Map<String, Value>) {
    if let Some(value) = document.get("rollover").and_then(Value::as_i64) {
        document.insert("rollover".to_string(), Value::Bool(value != 0));
    }
}

fn stamp(document: &mut Map<String, Value>, key: &str, now: &str) {
    if document.get(key).is_none_or(Value::is_null) {
        document.insert(key.to_string(), Value::String(now.to_string()));
    }
}

/// The API projection of a mirror document: the mirror-managed keys are local
/// bookkeeping, not fields the server validates.
fn api_payload(document: &Value) -> Value {
    let mut projected = document.clone();
    if let Value::Object(map) = &mut projected {
        for key in MIRROR_KEYS {
            map.remove(key);
        }
    }
    projected
}

/// The outbox projection: the API payload plus the per-entity translation of
/// mirror columns that the REST contract spells differently. An account sends
/// `archived` instead of the mirror's `archived_at`; a create only spells it
/// out when archived, so an active AccountCreate keeps its optional default.
fn outbox_payload(entity: Entity, document: &Value, op: MutationOp) -> Value {
    let mut projected = api_payload(document);
    if entity == Entity::Account {
        if let Value::Object(map) = &mut projected {
            if let Some(archived_at) = map.remove("archived_at") {
                let archived = !archived_at.is_null();
                if archived || op == MutationOp::Update {
                    map.insert("archived".to_string(), Value::Bool(archived));
                }
            }
        }
    }
    projected
}

fn local_change(
    entity: Entity,
    entity_id: &str,
    op: MutationOp,
    version: i64,
    payload: Value,
) -> RemoteChange {
    RemoteChange {
        seq: LOCAL_SEQ,
        entity,
        entity_id: entity_id.to_string(),
        op,
        version,
        payload,
    }
}

fn finish(entity_id: &str, version: i64, outcome: EnqueueOutcome) -> LocalWrite {
    let mutation_id = match outcome {
        EnqueueOutcome::Queued { mutation_id, .. } => mutation_id,
        EnqueueOutcome::Cancelled { mutation_id } => mutation_id,
    };
    LocalWrite {
        entity_id: entity_id.to_string(),
        mutation_id,
        version,
    }
}
