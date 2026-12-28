//! Local backup and restore for a device-only ledger.
//!
//! A local profile is the source of truth on the device, so the only way to
//! survive a lost device or a cleared data directory is a file the user keeps.
//! The document is the portable projection of the seven mirrored entities —
//! the same entity arrays the server exports, without tombstones, tokens or a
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
use std::num::NonZeroU32;

use base64::engine::general_purpose::STANDARD;
use base64::Engine as _;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM};
use ring::pbkdf2;
use ring::rand::{SecureRandom, SystemRandom};
use rusqlite::Connection;
use serde::Serialize;
use serde_json::{json, Map, Value};

use super::bootstrap::{clear_mirror, order_categories};
use super::profile::profile_in;
use super::write::write_in;
use super::{
    canonical_uuid, ensure_sync_state, list_active_page_in, now_iso, Entity, LocalStore,
    MutationOp, Profile, ProfileMode, Result, StoreError, LIST_LIMIT,
};

/// The largest backup document the importer accepts.
pub const MAX_BACKUP_BYTES: usize = 10 * 1024 * 1024;

/// The `app` value every local backup carries.
pub const BACKUP_APP: &str = "fin";

/// The `kind` value every local backup carries.
pub const BACKUP_KIND: &str = "fin-local-backup";

/// The plaintext backup schema this build writes and reads.
pub const BACKUP_SCHEMA_VERSION: i64 = 1;

/// The portable encrypted envelope schema shared with Android.
pub const BACKUP_ENVELOPE_SCHEMA_VERSION: i64 = 2;

/// The authenticated cipher of the portable encrypted envelope.
pub const BACKUP_ENCRYPTION_ALG: &str = "AES-256-GCM";

/// The key derivation function of the portable encrypted envelope.
pub const BACKUP_ENCRYPTION_KDF: &str = "PBKDF2-HMAC-SHA256";

/// The PBKDF2 iteration count fixed by the portable encrypted envelope.
pub const BACKUP_ENCRYPTION_ITERATIONS: u32 = 600_000;

/// The random salt length in bytes.
pub const BACKUP_SALT_BYTES: usize = 16;

/// The random AES-GCM nonce length in bytes.
pub const BACKUP_NONCE_BYTES: usize = 12;

/// The additional authenticated data of the portable encrypted envelope.
pub const BACKUP_ENCRYPTION_AAD: &str = "fin-local-backup:v2";

/// The message shown when AES-GCM rejects the passphrase or ciphertext.
pub const WRONG_PASSPHRASE_MESSAGE: &str =
    "The passphrase is wrong or the backup file is corrupted";

/// The message shown when a v2 backup is opened without a passphrase.
pub const ENCRYPTED_BACKUP_NEEDS_PASSPHRASE_MESSAGE: &str =
    "This backup is encrypted. Enter its passphrase to restore it.";

/// The message when a decrypted payload is not valid UTF-8.
const DECRYPT_FAILED_MESSAGE: &str = "The backup could not be decrypted";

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
/// The subscription directions the API accepts.
const SUBSCRIPTION_DIRECTIONS: [&str; 2] = ["expense", "income"];
/// The budget periods the API accepts.
const BUDGET_PERIODS: [&str; 4] = ["week", "month", "quarter", "year"];
/// The category buckets the API accepts.
const CATEGORY_BUCKETS: [&str; 3] = ["needs", "wants", "savings"];

/// The entity arrays of the envelope, in foreign-key insertion order.
const BACKUP_ARRAYS: [(&str, Entity); 7] = [
    ("accounts", Entity::Account),
    ("categories", Entity::Category),
    ("transactions", Entity::Transaction),
    ("subscriptions", Entity::Subscription),
    ("budgets", Entity::Budget),
    ("goals", Entity::Goal),
    ("fx_rates", Entity::FxRate),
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
const CATEGORY_FIELDS: [&str; 9] = [
    "id",
    "parent_id",
    "name",
    "kind",
    "color",
    "bucket",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a transaction.
const TRANSACTION_FIELDS: [&str; 15] = [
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
    "transfer_id",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of a subscription.
const SUBSCRIPTION_FIELDS: [&str; 12] = [
    "id",
    "merchant",
    "amount_minor",
    "currency",
    "cadence",
    "direction",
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
const GOAL_FIELDS: [&str; 10] = [
    "id",
    "name",
    "target_minor",
    "currency",
    "target_date",
    "account_id",
    "priority",
    "version",
    "created_at",
    "updated_at",
];
/// The server `*Out` projection of an fx rate.
const FX_RATE_FIELDS: [&str; 9] = [
    "id",
    "from_currency",
    "to_currency",
    "rate_date",
    "rate_micros",
    "source",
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
    pub fx_rates: usize,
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
            + self.fx_rates
    }
}

/// A validated backup document as the restore preview reads it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupPreview {
    pub exported_at: String,
    pub app_version: String,
    pub base_currency: String,
    pub counts: BackupCounts,
    /// True when the file was a v2 encrypted envelope.
    pub encrypted: bool,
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
    /// Exports the active ledger as a plaintext v1 `fin-local-backup` document.
    ///
    /// A server profile has no local backup: it keeps the server export.
    pub fn export_backup(&self, app_version: &str) -> Result<BackupExport> {
        self.export_backup_with_passphrase(app_version, None)
    }

    /// Exports the active ledger, encrypting it as the portable v2 envelope
    /// when `passphrase` is present and not empty.
    ///
    /// The profile and every entity page are read inside one SQLite read
    /// transaction, so a concurrent write cannot leave the document with
    /// dangling references or rows from two different snapshots.
    pub fn export_backup_with_passphrase(
        &self,
        app_version: &str,
        passphrase: Option<&str>,
    ) -> Result<BackupExport> {
        self.local_profile()?;
        let transaction = self.connection().unchecked_transaction()?;
        let profile = local_profile_in(&transaction)?;
        let exported_at = now_iso(&transaction)?;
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
            let rows = active_rows_in(&transaction, entity)?;
            let mut projected = Vec::with_capacity(rows.len());
            for row in &rows {
                projected.push(export_row(entity, row, &exported_at)?);
            }
            document.insert(key.to_string(), Value::Array(projected));
        }
        transaction.commit()?;
        let plaintext_document = Value::Object(document);
        let encoded_plaintext =
            serde_json::to_string_pretty(&plaintext_document).map_err(|error| {
                StoreError::InvalidBackup(format!("the backup could not be serialized: {error}"))
            })?;
        if encoded_plaintext.len() > MAX_BACKUP_BYTES {
            return Err(export_too_large(encoded_plaintext.len()));
        }
        let document = match passphrase.filter(|value| !value.is_empty()) {
            Some(passphrase) => {
                let envelope =
                    encrypt_backup_envelope_random(encoded_plaintext.as_bytes(), passphrase)?;
                if envelope.len() > MAX_BACKUP_BYTES {
                    return Err(export_too_large(envelope.len()));
                }
                serde_json::from_str(&envelope).map_err(|error| {
                    StoreError::InvalidBackup(format!(
                        "the encrypted backup could not be serialized: {error}"
                    ))
                })?
            }
            None => plaintext_document,
        };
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
        self.preview_backup_with_passphrase(contents, None)
    }

    /// Validates a plaintext or encrypted backup without touching the ledger.
    pub fn preview_backup_with_passphrase(
        &self,
        contents: &str,
        passphrase: Option<&str>,
    ) -> Result<BackupPreview> {
        self.local_profile()?;
        Ok(parse_backup(contents, passphrase)?.preview())
    }

    /// Replaces the ledger with a backup document in one transaction.
    ///
    /// The document is validated first, so a rejected restore never opens a
    /// write transaction. On success the mirror, outbox, conflicts and cursor
    /// are cleared, the profile keeps its identity and adopts the backup base
    /// currency, and every restored row is re-queued as a create so a later
    /// connection to an empty server uploads it.
    pub fn restore_backup(&mut self, contents: &str) -> Result<RestoreReport> {
        self.restore_backup_with_passphrase(contents, None)
    }

    /// Replaces the ledger with a plaintext or encrypted backup document.
    pub fn restore_backup_with_passphrase(
        &mut self,
        contents: &str,
        passphrase: Option<&str>,
    ) -> Result<RestoreReport> {
        self.local_profile()?;
        let document = parse_backup(contents, passphrase)?;
        let counts = document.counts;
        let transaction = self.connection_mut().transaction()?;
        let profile = local_profile_in(&transaction)?;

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
            (Entity::FxRate, document.fx_rates.as_slice()),
        ] {
            // Categories are a tree: a child cannot be inserted before its
            // parent, and the ordering is the same one a bootstrap uses. Fx
            // rates are independent rows restored in created_at/id order.
            let ordered = match entity {
                Entity::Category => order_categories(rows)?,
                Entity::FxRate => order_fx_rates(rows),
                _ => rows.to_vec(),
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
        local_profile_from(self.profile()?)
    }
}

/// The local profile read through an explicit connection, so a transaction
/// reads the same profile row every other query sees.
fn local_profile_in(conn: &Connection) -> Result<Profile> {
    local_profile_from(profile_in(conn)?)
}

fn local_profile_from(profile: Option<Profile>) -> Result<Profile> {
    let profile = profile.ok_or(StoreError::NoProfile)?;
    if profile.mode != ProfileMode::Local {
        return Err(StoreError::NotLocalProfile);
    }
    Ok(profile)
}

/// Every active row of one entity, read page by page inside the caller's
/// read transaction so a ledger larger than one page is exported completely
/// from a single snapshot.
fn active_rows_in(conn: &Connection, entity: Entity) -> Result<Vec<Value>> {
    let mut rows = Vec::new();
    let mut offset = 0_u32;
    loop {
        let page = list_active_page_in(conn, entity, offset, LIST_LIMIT)?;
        let length = page.len() as u32;
        rows.extend(page);
        if length < LIST_LIMIT {
            return Ok(rows);
        }
        offset += length;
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
        Entity::FxRate => &FX_RATE_FIELDS,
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
    encrypted: bool,
    accounts: Vec<Value>,
    categories: Vec<Value>,
    transactions: Vec<Value>,
    subscriptions: Vec<Value>,
    budgets: Vec<Value>,
    goals: Vec<Value>,
    fx_rates: Vec<Value>,
}

impl BackupDocument {
    fn preview(&self) -> BackupPreview {
        BackupPreview {
            exported_at: self.exported_at.clone(),
            app_version: self.app_version.clone(),
            base_currency: self.base_currency.clone(),
            counts: self.counts,
            encrypted: self.encrypted,
        }
    }
}

/// Parses and validates a whole document without writing anything.
///
/// Every rejection names the offending path, and a row-level one also carries
/// the row id, so the user can fix the file instead of guessing.
fn parse_backup(contents: &str, passphrase: Option<&str>) -> Result<BackupDocument> {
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

    if is_encrypted_envelope(root) {
        let plaintext = decrypt_envelope(root, passphrase)?;
        if plaintext.len() > MAX_BACKUP_BYTES {
            return Err(invalid(
                "file",
                format!(
                    "the backup is larger than 10 MiB ({} bytes); split or trim it first",
                    plaintext.len()
                ),
            ));
        }
        let text = String::from_utf8(plaintext)
            .map_err(|_| StoreError::InvalidBackup(DECRYPT_FAILED_MESSAGE.to_string()))?;
        let inner: Value = serde_json::from_str(&text)
            .map_err(|error| invalid("file", format!("the backup is not valid JSON: {error}")))?;
        let inner_root = inner
            .as_object()
            .ok_or_else(|| invalid("file", "the backup must be a JSON object"))?;
        let mut document = parse_plaintext_document(inner_root)?;
        document.encrypted = true;
        return Ok(document);
    }

    parse_plaintext_document(root)
}

fn parse_plaintext_document(root: &Map<String, Value>) -> Result<BackupDocument> {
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
            format!("must match ^[A-Z0-9]{{3,10}}$, got \"{base_currency}\""),
        ));
    }

    let accounts = validate_array(root, "accounts", account_row)?;
    let categories = validate_array(root, "categories", category_row)?;
    let transactions = validate_array(root, "transactions", transaction_row)?;
    let subscriptions = validate_array(root, "subscriptions", subscription_row)?;
    let budgets = validate_array(root, "budgets", budget_row)?;
    let goals = validate_array(root, "goals", goal_row)?;
    let fx_rates = validate_optional_array(root, "fx_rates", fx_rate_row)?;

    check_unique_ids(&[
        ("accounts", &accounts),
        ("categories", &categories),
        ("transactions", &transactions),
        ("subscriptions", &subscriptions),
        ("budgets", &budgets),
        ("goals", &goals),
        ("fx_rates", &fx_rates),
    ])?;
    check_references(&accounts, &categories, &transactions, &budgets, &goals)?;
    check_fx_rate_pairs(&fx_rates)?;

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
            fx_rates: fx_rates.len(),
        },
        encrypted: false,
        accounts,
        categories,
        transactions,
        subscriptions,
        budgets,
        goals,
        fx_rates,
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

    /// A display name must be a non-blank string, matching Android's parser.
    fn name(&self, key: &str) -> Result<String> {
        let value = self.string(key)?;
        if value.trim().is_empty() {
            return Err(self.fail(key, "must not be empty"));
        }
        Ok(value)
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
            return Err(self.fail(key, format!("must match ^[A-Z0-9]{{3,10}}$, got \"{value}\"")));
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

    fn optional_enumerate(&self, key: &str, allowed: &[&str]) -> Result<Option<String>> {
        match self.optional_string(key)? {
            Some(value) => {
                if !allowed.contains(&value.as_str()) {
                    return Err(self.fail(
                        key,
                        format!("must be one of {}, got \"{value}\"", allowed.join(", ")),
                    ));
                }
                Ok(Some(value))
            }
            None => Ok(None),
        }
    }

    fn optional_priority(&self, key: &str) -> Result<i64> {
        match self.optional_integer(key)? {
            Some(value) if (0..=10_000).contains(&value) => Ok(value),
            Some(value) => Err(self.fail(key, format!("must be between 0 and 10000, got {value}"))),
            None => Ok(100),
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

    /// The row version: required and never negative. Version 0 is a Room row
    /// and the shared file contract carries at least 1, matching Android.
    fn version(&self) -> Result<i64> {
        let version = self.integer("version")?;
        if version < 0 {
            return Err(self.fail("version", "must not be negative"));
        }
        Ok(version.max(1))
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
        let version = row.version()?;
        row.reject_tombstone()?;
        let mut payload = validate(&row)?;
        if let Value::Object(map) = &mut payload {
            map.insert("version".to_string(), Value::from(version));
        }
        payloads.push(payload);
    }
    Ok(payloads)
}

/// An entity array added after schema version 1 is optional: an older backup
/// without the key restores that entity as empty, while a present key must be
/// a valid array.
fn validate_optional_array(
    root: &Map<String, Value>,
    key: &str,
    validate: fn(&Row<'_>) -> Result<Value>,
) -> Result<Vec<Value>> {
    match root.get(key) {
        None => Ok(Vec::new()),
        Some(Value::Array(_)) => validate_array(root, key, validate),
        Some(other) => Err(invalid(key, format!("must be an array, got {other}"))),
    }
}

fn account_row(row: &Row<'_>) -> Result<Value> {
    Ok(json!({
        "id": row.id,
        "name": row.name("name")?,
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
        "name": row.name("name")?,
        "kind": row.enumerate("kind", &CATEGORY_KINDS)?,
        "color": row.optional_string("color")?,
        "bucket": row.optional_enumerate("bucket", &CATEGORY_BUCKETS)?,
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
        "transfer_id": row.optional_uuid("transfer_id")?,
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
    let direction = row
        .optional_enumerate("direction", &SUBSCRIPTION_DIRECTIONS)?
        .unwrap_or_else(|| "expense".to_string());
    Ok(json!({
        "id": row.id,
        "merchant": row.name("merchant")?,
        "amount_minor": row.integer("amount_minor")?,
        "currency": row.currency("currency")?,
        "cadence": row.enumerate("cadence", &CADENCES)?,
        "direction": direction,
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
        "name": row.name("name")?,
        "target_minor": row.integer("target_minor")?,
        "currency": row.currency("currency")?,
        "target_date": row.date("target_date")?,
        "account_id": row.optional_uuid("account_id")?,
        "priority": row.optional_priority("priority")?,
        "created_at": row.timestamp("created_at")?,
        "updated_at": row.timestamp("updated_at")?,
    }))
}

fn fx_rate_row(row: &Row<'_>) -> Result<Value> {
    let from_currency = row.currency("from_currency")?;
    let to_currency = row.currency("to_currency")?;
    if from_currency == to_currency {
        return Err(row.fail("from_currency", "must differ from to_currency"));
    }
    positive(row, "rate_micros")?;
    let source = row
        .optional_string("source")?
        .unwrap_or_else(|| "manual".to_string());
    if source.is_empty() || source.chars().count() > 40 {
        return Err(row.fail("source", "must be 1-40 characters"));
    }
    Ok(json!({
        "id": row.id,
        "from_currency": from_currency,
        "to_currency": to_currency,
        "rate_date": row.date("rate_date")?,
        "rate_micros": row.integer("rate_micros")?,
        "source": source,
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
    // One id identifies one row, in any of the seven arrays: both clients key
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

/// Rejects two active rows for the same pair and date: the server keeps the
/// active pair unique, so a backup cannot carry both.
fn check_fx_rate_pairs(fx_rates: &[Value]) -> Result<()> {
    let mut seen: HashMap<(&str, &str, &str), usize> = HashMap::new();
    for (index, row) in fx_rates.iter().enumerate() {
        let key = (
            row.get("from_currency")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            row.get("to_currency")
                .and_then(Value::as_str)
                .unwrap_or_default(),
            row.get("rate_date")
                .and_then(Value::as_str)
                .unwrap_or_default(),
        );
        if let Some(first) = seen.insert(key, index) {
            return Err(invalid(
                &format!("fx_rates[{index}].from_currency"),
                format!(
                    "repeats the pair and date {} -> {} on {} used by fx_rates[{first}]",
                    key.0, key.1, key.2
                ),
            ));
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

/// Orders fx rates by `(created_at, id)` so a restore queues its creates in a
/// deterministic order regardless of the order the document lists them.
fn order_fx_rates(rows: &[Value]) -> Vec<Value> {
    let mut ordered = rows.to_vec();
    ordered.sort_by(|left, right| fx_rate_sort_key(left).cmp(&fx_rate_sort_key(right)));
    ordered
}

fn fx_rate_sort_key(row: &Value) -> (&str, &str) {
    (
        row.get("created_at")
            .and_then(Value::as_str)
            .unwrap_or_default(),
        row.get("id").and_then(Value::as_str).unwrap_or_default(),
    )
}

pub(crate) fn is_currency(value: &str) -> bool {
    (3..=10).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_uppercase() || byte.is_ascii_digit())
}

/// A strict `YYYY-MM-DD` calendar date.
pub(crate) fn is_date(value: &str) -> bool {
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

fn export_too_large(bytes: usize) -> StoreError {
    StoreError::InvalidBackup(format!(
        "the backup would be {bytes} bytes, over the {} MiB restore limit; remove some rows and export again",
        MAX_BACKUP_BYTES / (1024 * 1024)
    ))
}

#[derive(Serialize)]
struct EncryptedBackupEnvelope {
    kind: &'static str,
    schema_version: i64,
    encryption: EncryptedBackupHeader,
    ciphertext: String,
}

#[derive(Serialize)]
struct EncryptedBackupHeader {
    alg: &'static str,
    kdf: &'static str,
    iterations: u32,
    salt: String,
    nonce: String,
}

/// Encrypts a plaintext v1 backup document into the portable v2 envelope.
///
/// The fixed salt and nonce parameters exist so the cross-client vector can
/// be asserted byte for byte; production callers use
/// [`encrypt_backup_envelope_random`]. The output is compact JSON with the
/// exact field order Android emits.
pub fn encrypt_backup_envelope(
    plaintext: &[u8],
    passphrase: &str,
    salt: &[u8],
    nonce: &[u8],
) -> Result<String> {
    if salt.len() != BACKUP_SALT_BYTES {
        return Err(envelope_invalid(
            "encryption.salt must be 16 bytes of standard base64",
        ));
    }
    if nonce.len() != BACKUP_NONCE_BYTES {
        return Err(envelope_invalid(
            "encryption.nonce must be 12 bytes of standard base64",
        ));
    }
    let key = derive_backup_key(passphrase, salt)?;
    let nonce_value = Nonce::try_assume_unique_for_key(nonce)
        .map_err(|_| envelope_invalid("encryption.nonce must be 12 bytes of standard base64"))?;
    let mut in_out = plaintext.to_vec();
    key.seal_in_place_append_tag(nonce_value, Aad::from(BACKUP_ENCRYPTION_AAD), &mut in_out)
        .map_err(|_| envelope_invalid("the backup could not be encrypted"))?;

    let envelope = EncryptedBackupEnvelope {
        kind: BACKUP_KIND,
        schema_version: BACKUP_ENVELOPE_SCHEMA_VERSION,
        encryption: EncryptedBackupHeader {
            alg: BACKUP_ENCRYPTION_ALG,
            kdf: BACKUP_ENCRYPTION_KDF,
            iterations: BACKUP_ENCRYPTION_ITERATIONS,
            salt: STANDARD.encode(salt),
            nonce: STANDARD.encode(nonce),
        },
        ciphertext: STANDARD.encode(&in_out),
    };
    serde_json::to_string(&envelope).map_err(|error| {
        StoreError::InvalidBackup(format!(
            "the encrypted backup could not be serialized: {error}"
        ))
    })
}

/// Encrypts a plaintext v1 document with a fresh random salt and nonce.
pub fn encrypt_backup_envelope_random(plaintext: &[u8], passphrase: &str) -> Result<String> {
    let random = SystemRandom::new();
    let mut salt = [0_u8; BACKUP_SALT_BYTES];
    let mut nonce = [0_u8; BACKUP_NONCE_BYTES];
    random
        .fill(&mut salt)
        .map_err(|_| envelope_invalid("the backup encryption could not generate a random salt"))?;
    random
        .fill(&mut nonce)
        .map_err(|_| envelope_invalid("the backup encryption could not generate a random nonce"))?;
    encrypt_backup_envelope(plaintext, passphrase, &salt, &nonce)
}

/// Decrypts the ciphertext of a v2 envelope.
///
/// AES-GCM authentication failures map to [`StoreError::WrongPassphrase`]:
/// a wrong passphrase and a tampered ciphertext are indistinguishable.
pub fn decrypt_backup_envelope(
    salt: &[u8],
    nonce: &[u8],
    ciphertext: &[u8],
    passphrase: &str,
) -> Result<Vec<u8>> {
    if salt.len() != BACKUP_SALT_BYTES {
        return Err(envelope_invalid(
            "encryption.salt must be 16 bytes of standard base64",
        ));
    }
    if nonce.len() != BACKUP_NONCE_BYTES {
        return Err(envelope_invalid(
            "encryption.nonce must be 12 bytes of standard base64",
        ));
    }
    let key = derive_backup_key(passphrase, salt)?;
    let nonce_value = Nonce::try_assume_unique_for_key(nonce)
        .map_err(|_| envelope_invalid("encryption.nonce must be 12 bytes of standard base64"))?;
    let mut in_out = ciphertext.to_vec();
    let plaintext = key
        .open_in_place(nonce_value, Aad::from(BACKUP_ENCRYPTION_AAD), &mut in_out)
        .map_err(|_| StoreError::WrongPassphrase)?;
    Ok(plaintext.to_vec())
}

fn derive_backup_key(passphrase: &str, salt: &[u8]) -> Result<LessSafeKey> {
    let iterations = NonZeroU32::new(BACKUP_ENCRYPTION_ITERATIONS)
        .ok_or_else(|| envelope_invalid("encryption.iterations must be 600000"))?;
    let mut key_bytes = [0_u8; 32];
    pbkdf2::derive(
        pbkdf2::PBKDF2_HMAC_SHA256,
        iterations,
        salt,
        passphrase.as_bytes(),
        &mut key_bytes,
    );
    let unbound = UnboundKey::new(&AES_256_GCM, &key_bytes)
        .map_err(|_| envelope_invalid("the backup encryption key could not be derived"))?;
    Ok(LessSafeKey::new(unbound))
}

fn envelope_invalid(message: impl Into<String>) -> StoreError {
    StoreError::InvalidBackup(message.into())
}

fn is_encrypted_envelope(root: &Map<String, Value>) -> bool {
    root.get("schema_version").and_then(Value::as_i64) == Some(BACKUP_ENVELOPE_SCHEMA_VERSION)
        || root.contains_key("encryption")
        || root.contains_key("ciphertext")
}

fn envelope_string(object: &Map<String, Value>, key: &str) -> Result<String> {
    match object.get(key) {
        Some(Value::String(value)) => Ok(value.clone()),
        Some(other) => Err(envelope_invalid(format!(
            "{key} must be a string, got {other}"
        ))),
        None => Err(envelope_invalid(format!("{key} is missing"))),
    }
}

fn envelope_base64(
    object: &Map<String, Value>,
    key: &str,
    expected_bytes: Option<usize>,
    path: &str,
) -> Result<Vec<u8>> {
    let raw = match object.get(key) {
        Some(Value::String(value)) => value.clone(),
        Some(_) => return Err(envelope_invalid(format!("{path} must be standard base64"))),
        None => {
            if expected_bytes.is_some() {
                return Err(envelope_invalid(format!("{path} must be standard base64")));
            }
            return Err(envelope_invalid(format!("{path} is missing")));
        }
    };
    let bytes = STANDARD
        .decode(raw)
        .map_err(|_| envelope_invalid(format!("{path} must be standard base64")))?;
    if let Some(expected) = expected_bytes {
        if bytes.len() != expected {
            return Err(envelope_invalid(format!(
                "{path} must be {expected} bytes of standard base64"
            )));
        }
    }
    Ok(bytes)
}

fn decrypt_envelope(root: &Map<String, Value>, passphrase: Option<&str>) -> Result<Vec<u8>> {
    let kind = envelope_string(root, "kind")?;
    if kind != BACKUP_KIND {
        return Err(envelope_invalid(format!(
            "kind must be \"{BACKUP_KIND}\", got \"{kind}\""
        )));
    }
    let schema_version = match root.get("schema_version") {
        Some(Value::Number(number)) => number
            .as_i64()
            .ok_or_else(|| envelope_invalid("schema_version must be the integer 2"))?,
        Some(_) => return Err(envelope_invalid("schema_version must be the integer 2")),
        None => return Err(envelope_invalid("schema_version is missing")),
    };
    if schema_version != BACKUP_ENVELOPE_SCHEMA_VERSION {
        return Err(envelope_invalid(format!(
            "schema_version must be {BACKUP_ENVELOPE_SCHEMA_VERSION}; this file is version {schema_version}"
        )));
    }
    let encryption = match root.get("encryption") {
        Some(Value::Object(encryption)) => encryption,
        Some(_) => return Err(envelope_invalid("encryption must be an object")),
        None => {
            return Err(envelope_invalid(
                "schema_version 2 requires an encryption object",
            ))
        }
    };
    let alg = match encryption.get("alg") {
        Some(Value::String(value)) => value.clone(),
        Some(_) => {
            return Err(envelope_invalid(format!(
                "encryption.alg must be \"{BACKUP_ENCRYPTION_ALG}\""
            )))
        }
        None => {
            return Err(envelope_invalid(format!(
                "encryption.alg must be \"{BACKUP_ENCRYPTION_ALG}\""
            )))
        }
    };
    if alg != BACKUP_ENCRYPTION_ALG {
        return Err(envelope_invalid(format!(
            "encryption.alg must be \"{BACKUP_ENCRYPTION_ALG}\""
        )));
    }
    let kdf = match encryption.get("kdf") {
        Some(Value::String(value)) => value.clone(),
        _ => {
            return Err(envelope_invalid(format!(
                "encryption.kdf must be \"{BACKUP_ENCRYPTION_KDF}\""
            )))
        }
    };
    if kdf != BACKUP_ENCRYPTION_KDF {
        return Err(envelope_invalid(format!(
            "encryption.kdf must be \"{BACKUP_ENCRYPTION_KDF}\""
        )));
    }
    let iterations = match encryption.get("iterations") {
        Some(Value::Number(number)) => number.as_i64(),
        _ => None,
    };
    if iterations != Some(i64::from(BACKUP_ENCRYPTION_ITERATIONS)) {
        return Err(envelope_invalid(format!(
            "encryption.iterations must be {BACKUP_ENCRYPTION_ITERATIONS}"
        )));
    }
    let salt = envelope_base64(
        encryption,
        "salt",
        Some(BACKUP_SALT_BYTES),
        "encryption.salt",
    )?;
    let nonce = envelope_base64(
        encryption,
        "nonce",
        Some(BACKUP_NONCE_BYTES),
        "encryption.nonce",
    )?;
    let ciphertext = envelope_base64(root, "ciphertext", None, "ciphertext")?;
    if ciphertext.is_empty() {
        return Err(envelope_invalid("ciphertext must not be empty"));
    }
    let Some(passphrase) = passphrase.filter(|value| !value.is_empty()) else {
        return Err(envelope_invalid(ENCRYPTED_BACKUP_NEEDS_PASSPHRASE_MESSAGE));
    };
    decrypt_backup_envelope(&salt, &nonce, &ciphertext, passphrase)
}
