//! Local backup and restore for a device-only ledger.
//!
//! A local profile is the source of truth on the device, so the only way to
//! survive a lost device or a cleared data directory is a file the user keeps.
//! The document is the portable projection of the six mirrored entities — the
//! same entity arrays the server exports, without tombstones, tokens or a
//! `user` object — wrapped in the `fin-local-backup` envelope.
//!
//! Export never mutates: it reads the active rows, normalizes the values SQLite
//! and Room store differently (`version` at least 1, `rollover` as a boolean,
//! UTC timestamps) and orders each array by `(created_at, id)`.
//!
//! Restore is replace-only and atomic. The whole document is validated before
//! any write, then one transaction clears the mirror, the outbox, the conflicts
//! and the cursor, adopts the backup base currency, inserts the rows in
//! foreign-key order and re-queues one `create` per row (base version 0) so a
//! later connection to an empty server uploads the restored ledger. A rejected
//! document leaves every local row, queued mutation, conflict, the cursor and
//! the profile exactly as they were.
//!
//! Only a local profile can export or restore: a server profile keeps the
//! server export, and this module never logs a row or a payload.
//!
//! The document is plaintext financial data. Nothing here writes it to the
//! disk, a log or a crash report; the caller decides where it is saved.

use std::collections::{HashMap, HashSet};

use serde_json::{json, Map, Value};

use super::bootstrap::{clear_mirror, order_categories};
use super::profile::profile_in;
use super::write::write_in;
use super::{
    canonical_uuid, ensure_sync_state, now_iso, Entity, LocalStore, MutationOp, Profile,
    ProfileMode, Result, StoreError, LIST_LIMIT,
};

/// The largest backup document the importer accepts.
pub const MAX_BACKUP_BYTES: usize = 10 * 1024 * 1024;

/// The `app` value every local backup carries.
pub const BACKUP_APP: &str = "fin";

/// The `kind` value every local backup carries.
pub const BACKUP_KIND: &str = "fin-local-backup";

/// The backup schema this build writes and reads.
pub const BACKUP_SCHEMA_VERSION: i64 = 1;

/// The message a server profile gets when it asks for a local backup.
pub const NOT_LOCAL_PROFILE_MESSAGE: &str = "local backup is available only for a local profile; this device is connected to a server, use the server export instead";

/// The account types the API accepts.
const ACCOUNT_TYPES: [&str; 6] = [
    "checking",
    "savings",
    "cash",
    "credit_card",
    "loan",
    "other",
];
/// The category kinds the API accepts.
const CATEGORY_KINDS: [&str; 3] = ["income", "expense", "transfer"];
/// The subscription cadences the API accepts.
const CADENCES: [&str; 4] = ["weekly", "monthly", "quarterly", "yearly"];
/// The subscription statuses the API accepts.
const SUBSCRIPTION_STATUSES: [&str; 4] = ["detected", "confirmed", "ignored", "cancelled"];
/// The budget periods the API accepts.
const BUDGET_PERIODS: [&str; 3] = ["month", "quarter", "year"];

/// The entity arrays of the envelope, in foreign-key insertion order.
const BACKUP_ARRAYS: [(&str, Entity); 6] = [
    ("accounts", Entity::Account),
    ("categories", Entity::Category),
    ("transactions", Entity::Transaction),
    ("subscriptions", Entity::Subscription),
    ("budgets", Entity::Budget),
    ("goals", Entity::Goal),
];

/// The server `*Out` projection of an account.
const ACCOUNT_FIELDS: [&str; 10] = [
    "id",
    "name",
    "type",
    "currency",
    "institution",
    "opening_balance_minor",
    "archived_at",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a category.
const CATEGORY_FIELDS: [&str; 8] = [
    "id",
    "parent_id",
    "name",
    "kind",
    "color",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a transaction.
const TRANSACTION_FIELDS: [&str; 14] = [
    "id",
    "account_id",
    "date",
    "amount_minor",
    "currency",
    "counterparty",
    "description",
    "category_id",
    "notes",
    "source",
    "external_id",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a subscription.
const SUBSCRIPTION_FIELDS: [&str; 11] = [
    "id",
    "merchant",
    "amount_minor",
    "currency",
    "cadence",
    "next_renewal",
    "status",
    "confidence",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a budget.
const BUDGET_FIELDS: [&str; 9] = [
    "id",
    "category_id",
    "period",
    "amount_minor",
    "currency",
    "rollover",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a goal.
const GOAL_FIELDS: [&str; 9] = [
    "id",
    "name",
    "target_minor",
    "currency",
    "target_date",
    "account_id",
    "version",
    "created_at",
    "updated_at",
];

/// How many rows of each entity a backup holds.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct BackupCounts {
    pub accounts: usize,
    pub categories: usize,
    pub transactions: usize,
    pub subscriptions: usize,
    pub budgets: usize,
    pub goals: usize,
}

impl BackupCounts {
    /// The total number of rows the document restores.
    pub fn total(self) -> usize {
        self.accounts
            + self.categories
            + self.transactions
            + self.subscriptions
            + self.budgets
            + self.goals
    }
}

/// A validated backup document as the restore preview reads it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupPreview {
    pub exported_at: String,
    pub app_version: String,
    pub base_currency: String,
    pub counts: BackupCounts,
}

/// The document plus the file name the user must save it under.
#[derive(Debug, Clone, PartialEq)]
pub struct BackupExport {
    pub file_name: String,
    pub document: Value,
}

/// A completed restore: the updated profile and how many rows were written.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RestoreReport {
    pub profile: Profile,
    pub counts: BackupCounts,
}

impl LocalStore {
    /// Exports the active ledger as a `fin-local-backup` document.
    ///
    /// A server profile has no local backup: it keeps the server export.
    pub fn export_backup(&self, app_version: &str) -> Result<BackupExport> {
        let profile = self.local_profile()?;
        let exported_at = now_iso(self.connection())?;
        let mut document = Map::new();
        document.insert("app".to_string(), json!(BACKUP_APP));
        document.insert("kind".to_string(), json!(BACKUP_KIND));
        document.insert("schema_version".to_string(), json!(BACKUP_SCHEMA_VERSION));
        document.insert("exported_at".to_string(), json!(exported_at));
        document.insert("app_version".to_string(), json!(app_version));
        document.insert(
            "profile".to_string(),
            json!({
                "profile_id": profile.profile_id,
                "base_currency": profile.base_currency,
            }),
        );
        for (key, entity) in BACKUP_ARRAYS {
            let rows = self.active_rows(entity)?;
            let mut projected = Vec::with_capacity(rows.len());
            for row in &rows {
                projected.push(export_row(entity, row, &exported_at)?);
            }
            document.insert(key.to_string(), Value::Array(projected));
        }
        let document = Value::Object(document);
        let encoded = serde_json::to_string_pretty(&document).map_err(|error| {
            StoreError::InvalidBackup(format!("the backup could not be serialized: {error}"))
        })?;
        if encoded.len() > MAX_BACKUP_BYTES {
            return Err(StoreError::InvalidBackup(format!(
                "the backup would be {} bytes, over the {} MiB restore limit; remove some rows and export again",
                encoded.len(),
                MAX_BACKUP_BYTES / (1024 * 1024)
            )));
        }
        Ok(BackupExport {
            file_name: backup_file_name(&exported_at),
            document,
        })
    }

    /// Validates a backup document without touching the ledger.
    ///
    /// The preview is what the restore confirmation shows: entity counts, the
    /// export timestamp, the writing app version and the base currency the
    /// device will adopt. A document the restore would reject fails here with
    /// the same message.
    pub fn preview_backup(&self, contents: &str) -> Result<BackupPreview> {
        self.local_profile()?;
        Ok(parse_backup(contents)?.preview())
    }

    /// Replaces the ledger with a backup document in one transaction.
    ///
    /// The document is validated first, so a rejected restore never opens a
    /// write transaction. On success the mirror, outbox, conflicts and cursor
    /// are cleared, the profile keeps its identity and adopts the backup base
    /// currency, and every restored row is re-queued as a create so a later
    /// connection to an empty server uploads it.
    pub fn restore_backup(&mut self, contents: &str) -> Result<RestoreReport> {
        let document = parse_backup(contents)?;
        let counts = document.counts;
        let transaction = self.connection_mut().transaction()?;
        let profile = profile_in(&transaction)?.ok_or(StoreError::NoProfile)?;
        if profile.mode != ProfileMode::Local {
            return Err(StoreError::NotLocalProfile);
        }

        clear_mirror(&transaction)?;
        transaction.execute_batch("DELETE FROM outbox_mutations; DELETE FROM conflicts;")?;
        ensure_sync_state(&transaction)?;
        let now = now_iso(&transaction)?;
        transaction.execute(
            "UPDATE sync_state
             SET last_seq = 0, bootstrapped_at = NULL, updated_at = ?1
             WHERE id = 1",
            [&now],
        )?;
        transaction.execute(
            "UPDATE profile SET base_currency = ?1 WHERE id = 1",
            [&document.base_currency],
        )?;

        for (entity, rows) in [
            (Entity::Account, document.accounts.as_slice()),
            (Entity::Category, document.categories.as_slice()),
            (Entity::Transaction, document.transactions.as_slice()),
            (Entity::Subscription, document.subscriptions.as_slice()),
            (Entity::Budget, document.budgets.as_slice()),
            (Entity::Goal, document.goals.as_slice()),
        ] {
            // Categories are a tree: a child cannot be inserted before its
            // parent, and the ordering is the same one a bootstrap uses.
            let ordered = if entity == Entity::Category {
                order_categories(rows)?
            } else {
                rows.to_vec()
            };
            for row in &ordered {
                let entity_id = row.get("id").and_then(Value::as_str).ok_or_else(|| {
                    StoreError::InvalidBackup(format!(
                        "{}: a validated row lost its id",
                        entity.as_str()
                    ))
                })?;
                write_in(
                    &transaction,
                    entity,
                    MutationOp::Create,
                    entity_id,
                    row,
                    &now,
                )?;
            }
        }

        transaction.commit()?;
        Ok(RestoreReport {
            profile: Profile {
                base_currency: document.base_currency,
                ..profile
            },
            counts,
        })
    }

    /// The local profile, or the typed refusal a server profile gets.
    fn local_profile(&self) -> Result<Profile> {
        let profile = self.profile()?.ok_or(StoreError::NoProfile)?;
        if profile.mode != ProfileMode::Local {
            return Err(StoreError::NotLocalProfile);
        }
        Ok(profile)
    }

    /// Every active row of one entity, read page by page so a ledger larger
    /// than one page is exported completely.
    fn active_rows(&self, entity: Entity) -> Result<Vec<Value>> {
        let mut rows = Vec::new();
        let mut offset = 0_u32;
        loop {
            let page = self.list_active_page(entity, offset, LIST_LIMIT)?;
            let length = page.len() as u32;
            rows.extend(page);
            if length < LIST_LIMIT {
                return Ok(rows);
            }
            offset += length;
        }
    }
}

/// The `fin-backup-YYYY-MM-DD.json` name for an export timestamp.
fn backup_file_name(exported_at: &str) -> String {
    let date = exported_at.get(..10).unwrap_or(exported_at);
    format!("fin-backup-{date}.json")
}

/// Projects one mirror row onto the server `*Out` fields, normalizing the
/// values the two local stores spell differently.
fn export_row(entity: Entity, row: &Value, now: &str) -> Result<Value> {
    let source = row.as_object().ok_or_else(|| {
        StoreError::InvalidPayload(format!(
            "the {} mirror row is not an object",
            entity.as_str()
        ))
    })?;
    let mut projected = Map::new();
    for key in out_fields(entity) {
        let value = source.get(*key).cloned().unwrap_or(Value::Null);
        projected.insert((*key).to_string(), export_value(key, value, now));
    }
    Ok(Value::Object(projected))
}

fn out_fields(entity: Entity) -> &'static [&'static str] {
    match entity {
        Entity::Account => &ACCOUNT_FIELDS,
        Entity::Category => &CATEGORY_FIELDS,
        Entity::Transaction => &TRANSACTION_FIELDS,
        Entity::Subscription => &SUBSCRIPTION_FIELDS,
        Entity::Budget => &BUDGET_FIELDS,
        Entity::Goal => &GOAL_FIELDS,
    }
}

fn export_value(key: &str, value: Value, now: &str) -> Value {
    match key {
        // Room stores a local row at version 0; the file always carries at
        // least 1 so both clients restore the same document.
        "version" => Value::from(value.as_i64().unwrap_or(1).max(1)),
        "rollover" => Value::Bool(
            value
                .as_bool()
                .unwrap_or_else(|| value.as_i64().is_some_and(|number| number != 0)),
        ),
        "created_at" | "updated_at" => Value::String(match value.as_str() {
            Some(text) => utc_iso(text),
            None => now.to_string(),
        }),
        "archived_at" => match value.as_str() {
            Some(text) => Value::String(utc_iso(text)),
            None => Value::Null,
        },
        _ => value,
    }
}

/// Canonical UTC spelling: a `+00:00` offset becomes the `Z` the API emits.
fn utc_iso(value: &str) -> String {
    match value.strip_suffix("+00:00") {
        Some(prefix) => format!("{prefix}Z"),
        None => value.to_string(),
    }
}

/// A validated document, ready to restore.
struct BackupDocument {
    exported_at: String,
    app_version: String,
    base_currency: String,
    counts: BackupCounts,
    accounts: Vec<Value>,
    categories: Vec<Value>,
    transactions: Vec<Value>,
    subscriptions: Vec<Value>,
    budgets: Vec<Value>,
    goals: Vec<Value>,
}

impl BackupDocument {
    fn preview(&self) -> BackupPreview {
        BackupPreview {
            exported_at: self.exported_at.clone(),
            app_version: self.app_version.clone(),
            base_currency: self.base_currency.clone(),
            counts: self.counts,
        }
    }
}

/// Parses and validates a whole document without writing anything.
///
/// Every rejection names the offending path, and a row-level one also carries
/// the row id, so the user can fix the file instead of guessing.
fn parse_backup(contents: &str) -> Result<BackupDocument> {
    if contents.len() > MAX_BACKUP_BYTES {
        return Err(invalid(
            "file",
            format!(
                "the backup is larger than 10 MiB ({} bytes); split or trim it first",
                contents.len()
            ),
        ));
    }
    let value: Value = serde_json::from_str(contents)
        .map_err(|error| invalid("file", format!("the backup is not valid JSON: {error}")))?;
    let root = value
        .as_object()
        .ok_or_else(|| invalid("file", "the backup must be a JSON object"))?;

    let app = root_string(root, "app")?;
    if app != BACKUP_APP {
        return Err(invalid(
            "app",
            format!("must be \"{BACKUP_APP}\", got \"{app}\""),
        ));
    }
    let kind = root_string(root, "kind")?;
    if kind != BACKUP_KIND {
        return Err(invalid(
            "kind",
            format!("must be \"{BACKUP_KIND}\", got \"{kind}\""),
        ));
    }
    let schema_version = root
        .get("schema_version")
        .ok_or_else(|| invalid("schema_version", "is missing"))?
        .as_i64()
        .ok_or_else(|| invalid("schema_version", "must be the integer 1"))?;
    if schema_version != BACKUP_SCHEMA_VERSION {
        return Err(invalid(
            "schema_version",
            format!("this build reads version {BACKUP_SCHEMA_VERSION}, got {schema_version}"),
        ));
    }
    let exported_at = root_timestamp(root, "exported_at")?;
    let app_version = root_string(root, "app_version")?;

    let profile = root
        .get("profile")
        .and_then(Value::as_object)
        .ok_or_else(|| {
            invalid(
                "profile",
                "a local backup has a profile object; a server export has a user object instead, use the server export from a server profile",
            )
        })?;
    if root.contains_key("user") {
        return Err(invalid(
            "user",
            "a local backup carries no user object; use the server export from a server profile",
        ));
    }
    let profile_id = profile_string(profile, "profile_id")?;
    let canonical = canonical_uuid(&profile_id).map_err(|_| {
        invalid(
            "profile.profile_id",
            format!("must be a UUID, got \"{profile_id}\""),
        )
    })?;
    if canonical != profile_id {
        return Err(invalid(
            "profile.profile_id",
            format!("must be the canonical lowercase UUID, got \"{profile_id}\""),
        ));
    }
    let base_currency = profile_string(profile, "base_currency")?;
    if !is_currency(&base_currency) {
        return Err(invalid(
            "profile.base_currency",
            format!("must match ^[A-Z]{{3}}$, got \"{base_currency}\""),
        ));
    }

    let accounts = validate_array(root, "accounts", account_row)?;
    let categories = validate_array(root, "categories", category_row)?;
    let transactions = validate_array(root, "transactions", transaction_row)?;
    let subscriptions = validate_array(root, "subscriptions", subscription_row)?;
    let budgets = validate_array(root, "budgets", budget_row)?;
    let goals = validate_array(root, "goals", goal_row)?;

    check_unique_ids(&[
        ("accounts", &accounts),
        ("categories", &categories),
        ("transactions", &transactions),
        ("subscriptions", &subscriptions),
        ("budgets", &budgets),
        ("goals", &goals),
    ])?;
    check_references(&accounts, &categories, &transactions, &budgets, &goals)?;

    Ok(BackupDocument {
        exported_at,
        app_version,
        base_currency,
        counts: BackupCounts {
            accounts: accounts.len(),
            categories: categories.len(),
            transactions: transactions.len(),
            subscriptions: subscriptions.len(),
            budgets: budgets.len(),
            goals: goals.len(),
        },
        accounts,
        categories,
        transactions,
        subscriptions,
        budgets,
        goals,
    })
}

fn invalid(path: &str, message: impl std::fmt::Display) -> StoreError {
    StoreError::InvalidBackup(format!("{path}: {message}"))
}

fn root_string(root: &Map<String, Value>, key: &str) -> Result<String> {
    match root.get(key) {
        Some(Value::String(value)) => Ok(value.clone()),
        Some(other) => Err(invalid(key, format!("must be a string, got {other}"))),
        None => Err(invalid(key, "is missing")),
    }
}

fn root_timestamp(root: &Map<String, Value>, key: &str) -> Result<String> {
    let value = root_string(root, key)?;
    if !is_timestamp(&value) {
        return Err(invalid(
            key,
            format!("must be an ISO-8601 UTC timestamp, got \"{value}\""),
        ));
    }
    Ok(value)
}

fn profile_string(profile: &Map<String, Value>, key: &str) -> Result<String> {
    let path = format!("profile.{key}");
    match profile.get(key) {
        Some(Value::String(value)) => Ok(value.clone()),
        Some(other) => Err(invalid(&path, format!("must be a string, got {other}"))),
        None => Err(invalid(&path, "is missing")),
    }
}

/// One row of an entity array, with the path and the id every message names.
struct Row<'a> {
    map: &'a Map<String, Value>,
    path: String,
    id: String,
}

impl<'a> Row<'a> {
    fn fail(&self, key: &str, message: impl std::fmt::Display) -> StoreError {
        invalid(&format!("{}.{key}", self.path), message)
    }

    fn required(&self, key: &str) -> Result<&'a Value> {
        self.map
            .get(key)
            .ok_or_else(|| self.fail(key, "is missing"))
    }

    fn string(&self, key: &str) -> Result<String> {
        match self.required(key)? {
            Value::String(value) => Ok(value.clone()),
            other => Err(self.fail(key, format!("must be a string, got {other}"))),
        }
    }

    fn optional_string(&self, key: &str) -> Result<Option<String>> {
        match self.map.get(key) {
            None | Some(Value::Null) => Ok(None),
            Some(Value::String(value)) => Ok(Some(value.clone())),
            Some(other) => Err(self.fail(key, format!("must be a string or null, got {other}"))),
        }
    }

    fn integer(&self, key: &str) -> Result<i64> {
        match self.required(key)? {
            Value::Number(number) => number
                .as_i64()
                .ok_or_else(|| self.fail(key, "must be an integer")),
            other => Err(self.fail(key, format!("must be an integer, got {other}"))),
        }
    }

    fn optional_integer(&self, key: &str) -> Result<Option<i64>> {
        match self.map.get(key) {
            None | Some(Value::Null) => Ok(None),
            Some(Value::Number(number)) => number
                .as_i64()
                .map(Some)
                .ok_or_else(|| self.fail(key, "must be an integer")),
            Some(other) => Err(self.fail(key, format!("must be an integer, got {other}"))),
        }
    }

    fn boolean(&self, key: &str) -> Result<bool> {
        match self.required(key)? {
            Value::Bool(value) => Ok(*value),
            other => Err(self.fail(key, format!("must be a boolean, got {other}"))),
        }
    }

    fn uuid(&self, key: &str) -> Result<String> {
        let value = self.string(key)?;
        self.check_uuid(key, &value)
    }

    fn optional_uuid(&self, key: &str) -> Result<Option<String>> {
        match self.optional_string(key)? {
            Some(value) => Ok(Some(self.check_uuid(key, &value)?)),
            None => Ok(None),
        }
    }

    fn check_uuid(&self, key: &str, value: &str) -> Result<String> {
        let canonical = canonical_uuid(value)
            .map_err(|_| self.fail(key, format!("must be a UUID, got \"{value}\"")))?;
        if canonical != value {
            return Err(self.fail(
                key,
                format!("must be the canonical lowercase UUID, got \"{value}\""),
            ));
        }
        Ok(canonical)
    }

    fn currency(&self, key: &str) -> Result<String> {
        let value = self.string(key)?;
        if !is_currency(&value) {
            return Err(self.fail(key, format!("must match ^[A-Z]{{3}}$, got \"{value}\"")));
        }
        Ok(value)
    }

    fn date(&self, key: &str) -> Result<String> {
        let value = self.string(key)?;
        if !is_date(&value) {
            return Err(self.fail(key, format!("must be a YYYY-MM-DD date, got \"{value}\"")));
        }
        Ok(value)
    }

    fn timestamp(&self, key: &str) -> Result<String> {
        let value = self.string(key)?;
        if !is_timestamp(&value) {
            return Err(self.fail(
                key,
                format!("must be an ISO-8601 UTC timestamp, got \"{value}\""),
            ));
        }
        Ok(value)
    }

    fn optional_timestamp(&self, key: &str) -> Result<Option<String>> {
        match self.optional_string(key)? {
            Some(value) => {
                if !is_timestamp(&value) {
                    return Err(self.fail(
                        key,
                        format!("must be an ISO-8601 UTC timestamp, got \"{value}\""),
                    ));
                }
                Ok(Some(value))
            }
            None => Ok(None),
        }
    }

    fn enumerate(&self, key: &str, allowed: &[&str]) -> Result<String> {
        let value = self.string(key)?;
        if !allowed.contains(&value.as_str()) {
            return Err(self.fail(
                key,
                format!("must be one of {}, got \"{value}\"", allowed.join(", ")),
            ));
        }
        Ok(value)
    }

    /// A backup carries live rows: a tombstone means the file was not exported
    /// by a client that filters them.
    fn reject_tombstone(&self) -> Result<()> {
        match self.map.get("deleted_at") {
            None | Some(Value::Null) => Ok(()),
            Some(_) => Err(self.fail(
                "deleted_at",
                "a backup carries no tombstones; export the ledger again instead",
            )),
        }
    }

    /// Version 0 is a Room row; the file always accepts at least 1.
    fn check_version(&self) -> Result<()> {
        match self.optional_integer("version")? {
            Some(version) if version < 0 => Err(self.fail("version", "must not be negative")),
            _ => Ok(()),
        }
    }
}

fn row_at<'a>(array: &str, index: usize, value: &'a Value) -> Result<Row<'a>> {
    let path = format!("{array}[{index}]");
    let map = value
        .as_object()
        .ok_or_else(|| invalid(&path, "must be a JSON object"))?;
    let raw = match map.get("id") {
        Some(Value::String(value)) => value,
        Some(other) => {
            return Err(invalid(
                &format!("{path}.id"),
                format!("must be a UUID string, got {other}"),
            ))
        }
        None => return Err(invalid(&format!("{path}.id"), "is missing")),
    };
    let id = canonical_uuid(raw).map_err(|_| {
        invalid(
            &format!("{path}.id"),
            format!("must be a UUID, got \"{raw}\""),
        )
    })?;
    if &id != raw {
        return Err(invalid(
            &format!("{path}.id"),
            format!("must be the canonical lowercase UUID, got \"{raw}\""),
        ));
    }
    Ok(Row { map, path, id })
}

fn validate_array(
    root: &Map<String, Value>,
    key: &str,
    validate: fn(&Row<'_>) -> Result<Value>,
) -> Result<Vec<Value>> {
    let rows = root
        .get(key)
        .ok_or_else(|| invalid(key, "is missing"))?
        .as_array()
        .ok_or_else(|| invalid(key, "must be an array"))?;
    let mut payloads = Vec::with_capacity(rows.len());
    for (index, value) in rows.iter().enumerate() {
        let row = row_at(key, index, value)?;
        row.check_version()?;
        row.reject_tombstone()?;
        payloads.push(validate(&row)?);
    }
    Ok(payloads)
}

fn account_row(row: &Row<'_>) -> Result<Value> {
    Ok(json!({
        "id": row.id,
        "name": row.string("name")?,
        "type": row.enumerate("type", &ACCOUNT_TYPES)?,
        "currency": row.currency("currency")?,
        "institution": row.optional_string("institution")?,
        "opening_balance_minor": row.optional_integer("opening_balance_minor")?.unwrap_or(0),
        "archived_at": row.optional_timestamp("archived_at")?,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn category_row(row: &Row<'_>) -> Result<Value> {
    Ok(json!({
        "id": row.id,
        "parent_id": row.optional_uuid("parent_id")?,
        "name": row.string("name")?,
        "kind": row.enumerate("kind", &CATEGORY_KINDS)?,
        "color": row.optional_string("color")?,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn transaction_row(row: &Row<'_>) -> Result<Value> {
    let amount = row.integer("amount_minor")?;
    if amount == 0 {
        return Err(row.fail("amount_minor", "must not be zero"));
    }
    Ok(json!({
        "id": row.id,
        "account_id": row.uuid("account_id")?,
        "date": row.date("date")?,
        "amount_minor": amount,
        "currency": row.currency("currency")?,
        "counterparty": row.optional_string("counterparty")?,
        "description": row.optional_string("description")?,
        "category_id": row.optional_uuid("category_id")?,
        "notes": row.optional_string("notes")?,
        "source": row.optional_string("source")?.unwrap_or_else(|| "manual".to_string()),
        "external_id": row.optional_string("external_id")?,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn subscription_row(row: &Row<'_>) -> Result<Value> {
    positive(row, "amount_minor")?;
    let confidence = row.integer("confidence")?;
    if !(0..=100).contains(&confidence) {
        return Err(row.fail("confidence", "must be between 0 and 100"));
    }
    Ok(json!({
        "id": row.id,
        "merchant": row.string("merchant")?,
        "amount_minor": row.integer("amount_minor")?,
        "currency": row.currency("currency")?,
        "cadence": row.enumerate("cadence", &CADENCES)?,
        "next_renewal": row.date("next_renewal")?,
        "status": row.enumerate("status", &SUBSCRIPTION_STATUSES)?,
        "confidence": confidence,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn budget_row(row: &Row<'_>) -> Result<Value> {
    positive(row, "amount_minor")?;
    Ok(json!({
        "id": row.id,
        "category_id": row.optional_uuid("category_id")?,
        "period": row.enumerate("period", &BUDGET_PERIODS)?,
        "amount_minor": row.integer("amount_minor")?,
        "currency": row.currency("currency")?,
        "rollover": row.boolean("rollover")?,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn goal_row(row: &Row<'_>) -> Result<Value> {
    positive(row, "target_minor")?;
    Ok(json!({
        "id": row.id,
        "name": row.string("name")?,
        "target_minor": row.integer("target_minor")?,
        "currency": row.currency("currency")?,
        "target_date": row.date("target_date")?,
        "account_id": row.optional_uuid("account_id")?,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn positive(row: &Row<'_>, key: &str) -> Result<()> {
    let value = row.integer(key)?;
    if value <= 0 {
        return Err(row.fail(key, "must be greater than zero"));
    }
    Ok(())
}

fn check_unique_ids(arrays: &[(&str, &Vec<Value>)]) -> Result<()> {
    // One id identifies one row, in any of the six arrays: both clients key
    // every table by it, and a duplicate would silently drop a row.
    let mut seen: HashMap<&str, String> = HashMap::new();
    for (key, rows) in arrays {
        for (index, row) in rows.iter().enumerate() {
            let path = format!("{key}[{index}].id");
            let id = row.get("id").and_then(Value::as_str).unwrap_or_default();
            if let Some(first) = seen.insert(id, path.clone()) {
                return Err(invalid(
                    &path,
                    format!("the id {id} already appears at {first}"),
                ));
            }
        }
    }
    Ok(())
}

/// Rejects a row that points at a row the document does not hold, and a
/// category tree with a cycle.
fn check_references(
    accounts: &[Value],
    categories: &[Value],
    transactions: &[Value],
    budgets: &[Value],
    goals: &[Value],
) -> Result<()> {
    let account_ids: HashSet<&str> = accounts
        .iter()
        .filter_map(|row| row.get("id").and_then(Value::as_str))
        .collect();
    let category_ids: HashSet<&str> = categories
        .iter()
        .filter_map(|row| row.get("id").and_then(Value::as_str))
        .collect();

    let mut parent_of: HashMap<&str, &str> = HashMap::new();
    for (index, row) in categories.iter().enumerate() {
        let Some(parent) = row.get("parent_id").and_then(Value::as_str) else {
            continue;
        };
        if !category_ids.contains(parent) {
            return Err(invalid(
                &format!("categories[{index}].parent_id"),
                format!("no category {parent} in this backup"),
            ));
        }
        if let Some(id) = row.get("id").and_then(Value::as_str) {
            parent_of.insert(id, parent);
        }
    }

    for (index, row) in categories.iter().enumerate() {
        let start = row.get("id").and_then(Value::as_str).unwrap_or_default();
        let mut visited: HashSet<&str> = HashSet::new();
        let mut cursor = parent_of.get(start).copied();
        while let Some(parent) = cursor {
            if parent == start || !visited.insert(parent) {
                return Err(invalid(
                    &format!("categories[{index}].parent_id"),
                    format!("the category {start} is in a parent cycle"),
                ));
            }
            cursor = parent_of.get(parent).copied();
        }
    }

    for (index, row) in transactions.iter().enumerate() {
        let account_id = row
            .get("account_id")
            .and_then(Value::as_str)
            .unwrap_or_default();
        if !account_ids.contains(account_id) {
            return Err(invalid(
                &format!("transactions[{index}].account_id"),
                format!("no account {account_id} in this backup"),
            ));
        }
        if let Some(category_id) = row.get("category_id").and_then(Value::as_str) {
            if !category_ids.contains(category_id) {
                return Err(invalid(
                    &format!("transactions[{index}].category_id"),
                    format!("no category {category_id} in this backup"),
                ));
            }
        }
    }

    for (index, row) in budgets.iter().enumerate() {
        if let Some(category_id) = row.get("category_id").and_then(Value::as_str) {
            if !category_ids.contains(category_id) {
                return Err(invalid(
                    &format!("budgets[{index}].category_id"),
                    format!("no category {category_id} in this backup"),
                ));
            }
        }
    }

    for (index, row) in goals.iter().enumerate() {
        if let Some(account_id) = row.get("account_id").and_then(Value::as_str) {
            if !account_ids.contains(account_id) {
                return Err(invalid(
                    &format!("goals[{index}].account_id"),
                    format!("no account {account_id} in this backup"),
                ));
            }
        }
    }

    Ok(())
}

fn is_currency(value: &str) -> bool {
    value.len() == 3 && value.bytes().all(|byte| byte.is_ascii_uppercase())
}

/// A strict `YYYY-MM-DD` calendar date.
fn is_date(value: &str) -> bool {
    let bytes = value.as_bytes();
    if bytes.len() != 10 || bytes[4] != b'-' || bytes[7] != b'-' {
        return false;
    }
    if !bytes
        .iter()
        .enumerate()
        .all(|(index, byte)| matches!(index, 4 | 7) || byte.is_ascii_digit())
    {
        return false;
    }
    let Ok(year) = value[..4].parse::<u32>() else {
        return false;
    };
    let Ok(month) = value[5..7].parse::<u32>() else {
        return false;
    };
    let Ok(day) = value[8..].parse::<u32>() else {
        return false;
    };
    (1..=12).contains(&month) && (1..=days_in_month(year, month)).contains(&day)
}

fn is_leap_year(year: u32) -> bool {
    (year.is_multiple_of(4) && !year.is_multiple_of(100)) || year.is_multiple_of(400)
}

fn days_in_month(year: u32, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if is_leap_year(year) => 29,
        2 => 28,
        _ => 0,
    }
}

/// An ISO-8601 UTC timestamp: `YYYY-MM-DDTHH:MM:SS[.fraction](Z|+00:00)`.
///
/// A local offset is rejected: a backup is UTC by contract, and a text sort of
/// the mirror must stay chronological.
fn is_timestamp(value: &str) -> bool {
    let Some((date, time)) = value.split_once('T') else {
        return false;
    };
    if !is_date(date) {
        return false;
    }
    let Some(time) = time
        .strip_suffix('Z')
        .or_else(|| time.strip_suffix("+00:00"))
    else {
        return false;
    };
    let (clock, fraction) = match time.split_once('.') {
        Some((clock, fraction)) => (clock, Some(fraction)),
        None => (time, None),
    };
    if let Some(fraction) = fraction {
        if fraction.is_empty()
            || fraction.len() > 9
            || !fraction.bytes().all(|byte| byte.is_ascii_digit())
        {
            return false;
        }
    }
    let parts: Vec<&str> = clock.split(':').collect();
    if parts.len() != 3 || parts.iter().any(|part| part.len() != 2) {
        return false;
    }
    let (Ok(hour), Ok(minute), Ok(second)) = (
        parts[0].parse::<u32>(),
        parts[1].parse::<u32>(),
        parts[2].parse::<u32>(),
    ) else {
        return false;
    };
    hour <= 23 && minute <= 59 && second <= 60
}
