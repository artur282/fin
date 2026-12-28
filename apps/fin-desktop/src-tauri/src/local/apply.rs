//! Applying pull batches to the local mirror.
//!
//! A batch is applied in one SQLite transaction. Each change is matched by
//! `(entity, entity_id, version)`: a missing row is created, an equal or newer
//! version overwrites the row because the pull is server-authoritative, an older
//! version is skipped, and a delete is written as a tombstone. The pull cursor
//! advances only after every change in the batch succeeded, so a replay of the
//! same page is idempotent and a failed page leaves both the rows and `last_seq`
//! untouched.

use rusqlite::{params, Connection};
use serde::de::DeserializeOwned;
use serde::Deserialize;
use serde_json::Value;

use super::{
    canonical_uuid, ensure_sync_state, now_iso, Entity, LocalStore, MutationOp, Result, StoreError,
};

/// One change from `GET /v1/sync/pull`.
#[derive(Debug, Clone, PartialEq)]
pub struct RemoteChange {
    pub seq: i64,
    pub entity: Entity,
    pub entity_id: String,
    pub op: MutationOp,
    pub version: i64,
    pub payload: Value,
}

/// What applying a batch wrote and where the cursor ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BatchOutcome {
    /// Changes that inserted or advanced a row.
    pub applied: usize,
    /// Changes older than the stored row.
    pub skipped: usize,
    /// The cursor after the batch.
    pub last_seq: i64,
}

impl LocalStore {
    /// Applies a whole pull page in one transaction and advances the cursor.
    pub fn apply_batch(&mut self, changes: &[RemoteChange], next_seq: i64) -> Result<BatchOutcome> {
        if next_seq < 0 {
            return Err(StoreError::InvalidPayload(format!(
                "next_seq must not be negative, got {next_seq}"
            )));
        }

        let transaction = self.connection_mut().transaction()?;
        ensure_sync_state(&transaction)?;
        let now = now_iso(&transaction)?;
        let mut applied = 0;
        let mut skipped = 0;
        for change in changes {
            if apply_change(&transaction, change, &now)? {
                applied += 1;
            } else {
                skipped += 1;
            }
        }

        let current: i64 =
            transaction.query_row("SELECT last_seq FROM sync_state WHERE id = 1", [], |row| {
                row.get(0)
            })?;
        let last_seq = current.max(next_seq);
        if last_seq != current {
            transaction.execute(
                "UPDATE sync_state SET last_seq = ?1, updated_at = ?2 WHERE id = 1",
                params![last_seq, now],
            )?;
        }
        transaction.commit()?;
        Ok(BatchOutcome {
            applied,
            skipped,
            last_seq,
        })
    }
}

pub(crate) fn apply_change(conn: &Connection, change: &RemoteChange, now: &str) -> Result<bool> {
    if change.seq < 0 {
        return Err(StoreError::InvalidPayload(format!(
            "seq must not be negative, got {}",
            change.seq
        )));
    }
    if change.version < 1 {
        return Err(StoreError::InvalidPayload(format!(
            "version must be at least 1, got {}",
            change.version
        )));
    }
    let entity_id = canonical_uuid(&change.entity_id)
        .map_err(|error| StoreError::InvalidPayload(format!("entity_id is not a UUID: {error}")))?;
    match change.entity {
        Entity::Account => apply_account(conn, &entity_id, change, now),
        Entity::Category => apply_category(conn, &entity_id, change, now),
        Entity::Transaction => apply_transaction(conn, &entity_id, change, now),
        Entity::Subscription => apply_subscription(conn, &entity_id, change, now),
        Entity::Budget => apply_budget(conn, &entity_id, change, now),
        Entity::Goal => apply_goal(conn, &entity_id, change, now),
        Entity::FxRate => apply_fx_rate(conn, &entity_id, change, now),
    }
}

fn apply_account(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: AccountFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        ACCOUNT_UPSERT,
        params![
            entity_id,
            fields.name,
            fields.account_type,
            fields.currency,
            fields.institution,
            fields.opening_balance_minor,
            fields.archived_at,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

fn apply_category(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: CategoryFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        CATEGORY_UPSERT,
        params![
            entity_id,
            fields.parent_id,
            fields.name,
            fields.kind,
            fields.color,
            fields.bucket,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

fn apply_transaction(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: TransactionFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        TRANSACTION_UPSERT,
        params![
            entity_id,
            fields.account_id,
            fields.date,
            fields.amount_minor,
            fields.currency,
            fields.counterparty,
            fields.description,
            fields.category_id,
            fields.notes,
            fields.source,
            fields.external_id,
            fields.transfer_id,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

fn apply_subscription(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: SubscriptionFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        SUBSCRIPTION_UPSERT,
        params![
            entity_id,
            fields.merchant,
            fields.amount_minor,
            fields.currency,
            fields.cadence,
            fields.direction,
            fields.next_renewal,
            fields.status,
            fields.confidence,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

fn apply_budget(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: BudgetFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        BUDGET_UPSERT,
        params![
            entity_id,
            fields.category_id,
            fields.period,
            fields.amount_minor,
            fields.currency,
            fields.rollover,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

fn apply_goal(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: GoalFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        GOAL_UPSERT,
        params![
            entity_id,
            fields.name,
            fields.target_minor,
            fields.currency,
            fields.target_date,
            fields.account_id,
            fields.priority,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

fn apply_fx_rate(
    conn: &Connection,
    entity_id: &str,
    change: &RemoteChange,
    now: &str,
) -> Result<bool> {
    let fields: FxRateFields = parse_fields(&change.payload)?;
    let deleted_at = tombstone(fields.deleted_at.as_deref(), change.op, now);
    let changed = conn.execute(
        FX_RATE_UPSERT,
        params![
            entity_id,
            fields.from_currency,
            fields.to_currency,
            fields.rate_date,
            fields.rate_micros,
            fields.source,
            change.version,
            fields.created_at,
            fields.updated_at,
            deleted_at,
        ],
    )?;
    Ok(changed > 0)
}

/// A delete always leaves a tombstone, using the payload timestamp when it has
/// one. Other operations keep whatever the payload declares.
fn tombstone(deleted_at: Option<&str>, op: MutationOp, now: &str) -> Option<String> {
    match op {
        MutationOp::Delete => Some(deleted_at.unwrap_or(now).to_string()),
        _ => deleted_at.map(str::to_string),
    }
}

fn parse_fields<T: DeserializeOwned>(payload: &Value) -> Result<T> {
    T::deserialize(payload).map_err(|error| StoreError::InvalidPayload(error.to_string()))
}

#[derive(Deserialize)]
struct AccountFields {
    name: String,
    #[serde(rename = "type")]
    account_type: String,
    currency: String,
    #[serde(default)]
    institution: Option<String>,
    #[serde(default)]
    opening_balance_minor: i64,
    #[serde(default)]
    archived_at: Option<String>,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

#[derive(Deserialize)]
struct CategoryFields {
    name: String,
    #[serde(default = "default_category_kind")]
    kind: String,
    #[serde(default)]
    parent_id: Option<String>,
    #[serde(default)]
    color: Option<String>,
    #[serde(default)]
    bucket: Option<String>,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

#[derive(Deserialize)]
struct TransactionFields {
    account_id: String,
    date: String,
    amount_minor: i64,
    currency: String,
    #[serde(default)]
    counterparty: Option<String>,
    #[serde(default)]
    description: Option<String>,
    #[serde(default)]
    category_id: Option<String>,
    #[serde(default)]
    notes: Option<String>,
    #[serde(default = "default_source")]
    source: String,
    #[serde(default)]
    external_id: Option<String>,
    #[serde(default)]
    transfer_id: Option<String>,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

#[derive(Deserialize)]
struct SubscriptionFields {
    merchant: String,
    amount_minor: i64,
    currency: String,
    #[serde(default = "default_cadence")]
    cadence: String,
    #[serde(default = "default_direction")]
    direction: String,
    next_renewal: String,
    #[serde(default = "default_status")]
    status: String,
    #[serde(default = "default_confidence")]
    confidence: i64,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

#[derive(Deserialize)]
struct BudgetFields {
    #[serde(default)]
    category_id: Option<String>,
    #[serde(default = "default_period")]
    period: String,
    amount_minor: i64,
    currency: String,
    #[serde(default)]
    rollover: bool,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

#[derive(Deserialize)]
struct GoalFields {
    name: String,
    target_minor: i64,
    currency: String,
    target_date: String,
    #[serde(default)]
    account_id: Option<String>,
    #[serde(default = "default_priority")]
    priority: i64,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

#[derive(Deserialize)]
struct FxRateFields {
    from_currency: String,
    to_currency: String,
    rate_date: String,
    rate_micros: i64,
    #[serde(default = "default_source")]
    source: String,
    #[serde(default)]
    created_at: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    deleted_at: Option<String>,
}

fn default_category_kind() -> String {
    "expense".to_string()
}

fn default_source() -> String {
    "manual".to_string()
}

fn default_cadence() -> String {
    "monthly".to_string()
}

fn default_direction() -> String {
    "expense".to_string()
}

fn default_status() -> String {
    "detected".to_string()
}

fn default_confidence() -> i64 {
    50
}

fn default_period() -> String {
    "month".to_string()
}

fn default_priority() -> i64 {
    100
}

const ACCOUNT_UPSERT: &str = "
INSERT INTO accounts
    (id, name, type, currency, institution, opening_balance_minor,
     archived_at, version, created_at, updated_at, deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
ON CONFLICT(id) DO UPDATE SET
    name = excluded.name,
    type = excluded.type,
    currency = excluded.currency,
    institution = excluded.institution,
    opening_balance_minor = excluded.opening_balance_minor,
    archived_at = excluded.archived_at,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= accounts.version
";

const CATEGORY_UPSERT: &str = "
INSERT INTO categories
    (id, parent_id, name, kind, color, bucket, version, created_at, updated_at,
     deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
ON CONFLICT(id) DO UPDATE SET
    parent_id = excluded.parent_id,
    name = excluded.name,
    kind = excluded.kind,
    color = excluded.color,
    bucket = excluded.bucket,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= categories.version
";

const TRANSACTION_UPSERT: &str = "
INSERT INTO transactions
    (id, account_id, date, amount_minor, currency, counterparty, description,
     category_id, notes, source, external_id, transfer_id, version, created_at,
     updated_at, deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16)
ON CONFLICT(id) DO UPDATE SET
    account_id = excluded.account_id,
    date = excluded.date,
    amount_minor = excluded.amount_minor,
    currency = excluded.currency,
    counterparty = excluded.counterparty,
    description = excluded.description,
    category_id = excluded.category_id,
    notes = excluded.notes,
    source = excluded.source,
    external_id = excluded.external_id,
    transfer_id = excluded.transfer_id,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= transactions.version
";

const SUBSCRIPTION_UPSERT: &str = "
INSERT INTO subscriptions
    (id, merchant, amount_minor, currency, cadence, direction, next_renewal,
     status, confidence, version, created_at, updated_at, deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
ON CONFLICT(id) DO UPDATE SET
    merchant = excluded.merchant,
    amount_minor = excluded.amount_minor,
    currency = excluded.currency,
    cadence = excluded.cadence,
    direction = excluded.direction,
    next_renewal = excluded.next_renewal,
    status = excluded.status,
    confidence = excluded.confidence,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= subscriptions.version
";

const BUDGET_UPSERT: &str = "
INSERT INTO budgets
    (id, category_id, period, amount_minor, currency, rollover, version,
     created_at, updated_at, deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
ON CONFLICT(id) DO UPDATE SET
    category_id = excluded.category_id,
    period = excluded.period,
    amount_minor = excluded.amount_minor,
    currency = excluded.currency,
    rollover = excluded.rollover,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= budgets.version
";

const GOAL_UPSERT: &str = "
INSERT INTO goals
    (id, name, target_minor, currency, target_date, account_id, priority,
     version, created_at, updated_at, deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
ON CONFLICT(id) DO UPDATE SET
    name = excluded.name,
    target_minor = excluded.target_minor,
    currency = excluded.currency,
    target_date = excluded.target_date,
    account_id = excluded.account_id,
    priority = excluded.priority,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= goals.version
";

const FX_RATE_UPSERT: &str = "
INSERT INTO fx_rates
    (id, from_currency, to_currency, rate_date, rate_micros, source, version,
     created_at, updated_at, deleted_at)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
ON CONFLICT(id) DO UPDATE SET
    from_currency = excluded.from_currency,
    to_currency = excluded.to_currency,
    rate_date = excluded.rate_date,
    rate_micros = excluded.rate_micros,
    source = excluded.source,
    version = excluded.version,
    created_at = excluded.created_at,
    updated_at = excluded.updated_at,
    deleted_at = excluded.deleted_at
WHERE excluded.version >= fx_rates.version
";
