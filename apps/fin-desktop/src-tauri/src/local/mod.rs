//! Native local store for the Fin desktop shell.
//!
//! The store is a single-user SQLite mirror of the seven synced entities
//! (`accounts`, `categories`, `transactions`, `subscriptions`, `budgets`,
//! `goals`, `fx_rates`) plus the write outbox, the pull cursor and the
//! conflicts the server refused. It is the data foundation of the offline
//! slice: no Tauri and no UI code lives here, and the store itself never opens
//! a socket — the sync engine talks to the API through the [`SyncApi`] trait.
//!
//! Invariants:
//!
//! - Ids are canonical lowercase UUID strings, money is integer minor units and
//!   every date or timestamp is an ISO-8601 string, so SQLite text order is
//!   chronological.
//! - `version` is the server version of the row; `deleted_at` marks a tombstone.
//!   Reads exclude tombstones, but the rows stay on disk so a pull can replay
//!   the same id and version without resurrecting them.
//! - Every connection runs with foreign keys enabled and the database is in WAL
//!   mode.
//! - `schema_migrations` records the applied DDL; [`SCHEMA_VERSION`] is the
//!   version this build implements.
//! - Auth tokens are never stored here.
#![forbid(unsafe_code)]

mod apply;
mod backup;
mod bootstrap;
mod conflicts;
mod connect;
mod credentials;
mod http;
mod outbox;
mod profile;
mod push;
mod schema;
mod sync;
#[cfg(test)]
mod tests;
mod write;

pub use apply::{BatchOutcome, RemoteChange};
pub use backup::{
    decrypt_backup_envelope, encrypt_backup_envelope, encrypt_backup_envelope_random, BackupCounts,
    BackupExport, BackupPreview, RestoreReport, BACKUP_APP, BACKUP_ENCRYPTION_AAD,
    BACKUP_ENCRYPTION_ALG, BACKUP_ENCRYPTION_ITERATIONS, BACKUP_ENCRYPTION_KDF,
    BACKUP_ENVELOPE_SCHEMA_VERSION, BACKUP_KIND, BACKUP_NONCE_BYTES, BACKUP_SALT_BYTES,
    BACKUP_SCHEMA_VERSION, ENCRYPTED_BACKUP_NEEDS_PASSPHRASE_MESSAGE, MAX_BACKUP_BYTES,
    NOT_LOCAL_PROFILE_MESSAGE, WRONG_PASSPHRASE_MESSAGE,
};
pub use bootstrap::BootstrapSnapshot;
pub use conflicts::Conflict;
pub use connect::{snapshot_is_empty, ConnectHttpClient, LoginResponse, LoginTokens, LoginUser};
pub use credentials::{
    CredentialError, CredentialStore, KeyringCredentialStore, MemoryCredentialStore,
    StoredServerCredentials, CREDENTIALS_NOT_SAVED_NOTICE, CREDENTIALS_UNAVAILABLE_MESSAGE,
    KEYRING_SERVICE, KEYRING_USERNAME,
};
pub use http::SyncHttpClient;
pub use outbox::{EnqueueOutcome, NewMutation, PendingMutation};
pub use profile::{Profile, ProfileMode, DEFAULT_BASE_CURRENCY};
pub use push::{AppliedPush, PushConflict, PushOutcome};
pub use sync::{
    AppliedMutation, BootstrapResponse, ConflictEntry, PullChange, PullResponse, PushMutation,
    PushRequest, PushResponse, SyncApi, SyncError, SyncRunner, SyncSummary, PULL_PAGE, PUSH_BATCH,
};
pub use write::{LocalWrite, LocalWriteRequest};

use std::fmt;
use std::path::Path;
use std::str::FromStr;

use rusqlite::types::ValueRef;
use rusqlite::Connection;
use serde_json::{Map, Value};

/// Schema version implemented by this build.
pub const SCHEMA_VERSION: u32 = 4;

/// The number of mirror rows one bounded list query returns by default.
pub const LIST_LIMIT: u32 = 500;

/// The seven entities mirrored from the server.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Entity {
    Account,
    Category,
    Transaction,
    Subscription,
    Budget,
    Goal,
    FxRate,
}

impl Entity {
    /// Every mirrored entity, in the order the server bootstraps them.
    pub const ALL: [Entity; 7] = [
        Entity::Account,
        Entity::Category,
        Entity::Transaction,
        Entity::Subscription,
        Entity::Budget,
        Entity::Goal,
        Entity::FxRate,
    ];

    /// The API name of the entity, as used by sync payloads.
    pub fn as_str(self) -> &'static str {
        match self {
            Entity::Account => "account",
            Entity::Category => "category",
            Entity::Transaction => "transaction",
            Entity::Subscription => "subscription",
            Entity::Budget => "budget",
            Entity::Goal => "goal",
            Entity::FxRate => "fx_rate",
        }
    }

    /// The local table that mirrors the entity.
    pub(crate) fn table(self) -> &'static str {
        match self {
            Entity::Account => "accounts",
            Entity::Category => "categories",
            Entity::Transaction => "transactions",
            Entity::Subscription => "subscriptions",
            Entity::Budget => "budgets",
            Entity::Goal => "goals",
            Entity::FxRate => "fx_rates",
        }
    }
}

impl FromStr for Entity {
    type Err = StoreError;

    fn from_str(value: &str) -> Result<Self> {
        match value {
            "account" => Ok(Entity::Account),
            "category" => Ok(Entity::Category),
            "transaction" => Ok(Entity::Transaction),
            "subscription" => Ok(Entity::Subscription),
            "budget" => Ok(Entity::Budget),
            "goal" => Ok(Entity::Goal),
            "fx_rate" => Ok(Entity::FxRate),
            other => Err(StoreError::UnsupportedEntity(other.to_string())),
        }
    }
}

/// The operation a mutation performs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MutationOp {
    Create,
    Update,
    Delete,
}

impl MutationOp {
    /// The API name of the operation.
    pub fn as_str(self) -> &'static str {
        match self {
            MutationOp::Create => "create",
            MutationOp::Update => "update",
            MutationOp::Delete => "delete",
        }
    }
}

impl FromStr for MutationOp {
    type Err = StoreError;

    fn from_str(value: &str) -> Result<Self> {
        match value {
            "create" => Ok(MutationOp::Create),
            "update" => Ok(MutationOp::Update),
            "delete" => Ok(MutationOp::Delete),
            other => Err(StoreError::UnsupportedOperation(other.to_string())),
        }
    }
}

/// Everything the local store can fail with.
#[derive(Debug)]
pub enum StoreError {
    /// SQLite reported a failure.
    Sqlite(rusqlite::Error),
    /// A JSON document could not be encoded or decoded.
    Json(serde_json::Error),
    /// The entity name is not one of the seven synced entities.
    UnsupportedEntity(String),
    /// The operation is not create, update or delete.
    UnsupportedOperation(String),
    /// The database schema is newer than this build understands.
    SchemaTooNew { found: i64, supported: u32 },
    /// A remote change or write did not carry the fields the mirror needs.
    InvalidPayload(String),
    /// A local write targets a row the mirror does not hold as active.
    MissingRow { entity: String, entity_id: String },
    /// A local mutation cannot be enqueued as requested.
    InvalidMutation(String),
    /// The mirror cannot be replaced while mutations are queued.
    InvalidBootstrap { pending: i64 },
    /// A push response named a mutation the outbox does not hold.
    UnknownMutation(String),
    /// An operation needs a device profile and the store holds none.
    NoProfile,
    /// A local backup document was rejected before it touched the ledger.
    InvalidBackup(String),
    /// AES-GCM rejected the backup passphrase or the ciphertext was tampered with.
    WrongPassphrase,
    /// Local backup is a device feature; this install is a server profile.
    NotLocalProfile,
}

impl fmt::Display for StoreError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            StoreError::Sqlite(error) => write!(formatter, "sqlite error: {error}"),
            StoreError::Json(error) => write!(formatter, "json error: {error}"),
            StoreError::UnsupportedEntity(entity) => {
                write!(formatter, "unsupported entity: {entity}")
            }
            StoreError::UnsupportedOperation(operation) => {
                write!(formatter, "unsupported operation: {operation}")
            }
            StoreError::SchemaTooNew { found, supported } => write!(
                formatter,
                "database schema version {found} is newer than the supported version {supported}"
            ),
            StoreError::InvalidPayload(error) => {
                write!(formatter, "invalid change payload: {error}")
            }
            StoreError::MissingRow { entity, entity_id } => {
                write!(formatter, "no active {entity} row with id {entity_id}")
            }
            StoreError::InvalidMutation(error) => write!(formatter, "invalid mutation: {error}"),
            StoreError::InvalidBootstrap { pending } => write!(
                formatter,
                "cannot replace the mirror from a bootstrap while {pending} mutation(s) are pending"
            ),
            StoreError::UnknownMutation(mutation_id) => {
                write!(formatter, "the outbox has no mutation {mutation_id}")
            }
            StoreError::NoProfile => {
                write!(formatter, "there is no device profile yet")
            }
            StoreError::InvalidBackup(error) => write!(formatter, "invalid backup: {error}"),
            StoreError::WrongPassphrase => write!(formatter, "{WRONG_PASSPHRASE_MESSAGE}"),
            StoreError::NotLocalProfile => write!(formatter, "{NOT_LOCAL_PROFILE_MESSAGE}"),
        }
    }
}

impl std::error::Error for StoreError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            StoreError::Sqlite(error) => Some(error),
            StoreError::Json(error) => Some(error),
            _ => None,
        }
    }
}

impl From<rusqlite::Error> for StoreError {
    fn from(error: rusqlite::Error) -> Self {
        StoreError::Sqlite(error)
    }
}

impl From<serde_json::Error> for StoreError {
    fn from(error: serde_json::Error) -> Self {
        StoreError::Json(error)
    }
}

/// Result alias for the store API.
pub type Result<T> = std::result::Result<T, StoreError>;

/// The local SQLite store.
///
/// The store owns a single connection: writes use explicit transactions and the
/// UI can share the value behind a mutex once it is wired into Tauri.
pub struct LocalStore {
    conn: Connection,
}

impl fmt::Debug for LocalStore {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.debug_struct("LocalStore").finish_non_exhaustive()
    }
}

impl LocalStore {
    /// Opens (creating it when needed) the database at `path` and migrates it.
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        let mut conn = Connection::open(path)?;
        configure(&conn)?;
        migrate(&mut conn)?;
        Ok(Self { conn })
    }

    /// The highest applied schema migration.
    pub fn schema_version(&self) -> Result<i64> {
        applied_version(&self.conn)
    }

    /// The last change sequence applied from a pull batch.
    pub fn last_seq(&self) -> Result<i64> {
        Ok(self.conn.query_row(
            "SELECT COALESCE((SELECT last_seq FROM sync_state WHERE id = 1), 0)",
            [],
            |row| row.get(0),
        )?)
    }

    /// How many live (not soft-deleted) rows of `entity` the mirror holds.
    pub fn count_active(&self, entity: Entity) -> Result<i64> {
        let sql = format!(
            "SELECT COUNT(*) FROM {} WHERE deleted_at IS NULL",
            entity.table()
        );
        Ok(self.conn.query_row(&sql, [], |row| row.get(0))?)
    }

    /// Reads one mirrored row as a JSON object keyed by column name.
    ///
    /// Money stays in minor units and SQLite booleans stay 0/1. Tombstones are
    /// returned: the row is gone from lists but still on disk.
    pub fn entity_json(&self, entity: Entity, entity_id: &str) -> Result<Option<Value>> {
        entity_json_in(&self.conn, entity, entity_id)
    }

    /// Active rows of `entity`, oldest first, at most [`LIST_LIMIT`] rows.
    ///
    /// Tombstones are excluded. The rows are the same JSON documents
    /// [`Self::entity_json`] returns, ordered by `(created_at, id)` so the list
    /// is stable across calls.
    pub fn list_active(&self, entity: Entity) -> Result<Vec<Value>> {
        self.list_active_limited(entity, LIST_LIMIT)
    }

    /// [`Self::list_active`] with an explicit cap, for a caller that pages.
    pub fn list_active_limited(&self, entity: Entity, limit: u32) -> Result<Vec<Value>> {
        self.list_active_page(entity, 0, limit)
    }

    /// One page of the active rows of `entity`, ordered by `(created_at, id)`.
    ///
    /// The page is the unit a caller walks with `offset`, so a mirror larger
    /// than one page is read completely instead of silently truncated. Each
    /// call is bounded by `limit`; the caller decides when it has every row.
    pub fn list_active_page(&self, entity: Entity, offset: u32, limit: u32) -> Result<Vec<Value>> {
        list_active_page_in(&self.conn, entity, offset, limit)
    }

    pub(crate) fn connection(&self) -> &Connection {
        &self.conn
    }

    pub(crate) fn connection_mut(&mut self) -> &mut Connection {
        &mut self.conn
    }
}

/// [`LocalStore::entity_json`] against an explicit connection, so a caller
/// inside a transaction reads the row it is about to change.
pub(crate) fn entity_json_in(
    conn: &Connection,
    entity: Entity,
    entity_id: &str,
) -> Result<Option<Value>> {
    let sql = format!("SELECT * FROM {} WHERE id = ?1", entity.table());
    let mut statement = conn.prepare(&sql)?;
    let columns: Vec<String> = statement.column_names().map(str::to_string).collect();
    let mut rows = statement.query([entity_id])?;
    let Some(row) = rows.next()? else {
        return Ok(None);
    };
    Ok(Some(row_json(row, &columns)?))
}

/// One page of active rows against an explicit connection, so a caller inside
/// a read transaction sees every page from the same snapshot.
pub(crate) fn list_active_page_in(
    conn: &Connection,
    entity: Entity,
    offset: u32,
    limit: u32,
) -> Result<Vec<Value>> {
    let sql = format!(
        "SELECT * FROM {} WHERE deleted_at IS NULL
         ORDER BY created_at ASC, id ASC
         LIMIT ?1 OFFSET ?2",
        entity.table()
    );
    let mut statement = conn.prepare(&sql)?;
    let columns: Vec<String> = statement.column_names().map(str::to_string).collect();
    let mut rows = statement.query([i64::from(limit), i64::from(offset)])?;
    let mut documents = Vec::new();
    while let Some(row) = rows.next()? {
        documents.push(row_json(row, &columns)?);
    }
    Ok(documents)
}

/// Renders one row as a JSON object keyed by column name.
///
/// Money stays in minor units and SQLite booleans stay 0/1. A blob becomes an
/// array of bytes, which keeps the document lossless without a schema.
fn row_json(row: &rusqlite::Row<'_>, columns: &[String]) -> Result<Value> {
    let mut document = Map::new();
    for (index, column) in columns.iter().enumerate() {
        let value = match row.get_ref(index)? {
            ValueRef::Null => Value::Null,
            ValueRef::Integer(value) => Value::from(value),
            ValueRef::Real(value) => Value::from(value),
            ValueRef::Text(bytes) => Value::from(String::from_utf8_lossy(bytes).into_owned()),
            ValueRef::Blob(bytes) => {
                Value::Array(bytes.iter().map(|byte| Value::from(*byte)).collect())
            }
        };
        document.insert(column.clone(), value);
    }
    Ok(Value::Object(document))
}

fn configure(conn: &Connection) -> Result<()> {
    // WAL is requested for every database. SQLite keeps the rollback journal on
    // filesystems that refuse it, so the resulting mode is not treated as fatal.
    conn.query_row("PRAGMA journal_mode = WAL", [], |_row| Ok(()))?;
    conn.execute_batch("PRAGMA foreign_keys = ON")?;
    Ok(())
}

fn migrate(conn: &mut Connection) -> Result<()> {
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS schema_migrations (
            version INTEGER PRIMARY KEY NOT NULL,
            applied_at TEXT NOT NULL
        ) STRICT",
    )?;
    let current = applied_version(conn)?;
    if current > i64::from(SCHEMA_VERSION) {
        return Err(StoreError::SchemaTooNew {
            found: current,
            supported: SCHEMA_VERSION,
        });
    }
    for migration in schema::MIGRATIONS {
        if i64::from(migration.version) <= current {
            continue;
        }
        let transaction = conn.transaction()?;
        transaction.execute_batch(migration.sql)?;
        transaction.execute(
            "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
            rusqlite::params![i64::from(migration.version), now_iso(&transaction)?],
        )?;
        transaction.commit()?;
    }
    Ok(())
}

fn applied_version(conn: &Connection) -> Result<i64> {
    Ok(conn.query_row(
        "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
        [],
        |row| row.get(0),
    )?)
}

/// The current UTC time as an ISO-8601 string with millisecond precision.
pub(crate) fn now_iso(conn: &Connection) -> Result<String> {
    Ok(
        conn.query_row("SELECT strftime('%Y-%m-%dT%H:%M:%fZ', 'now')", [], |row| {
            row.get(0)
        })?,
    )
}

/// Parses an id into its canonical lowercase hyphenated form.
pub(crate) fn canonical_uuid(value: &str) -> std::result::Result<String, uuid::Error> {
    uuid::Uuid::parse_str(value).map(|uuid| uuid.to_string())
}

/// Inserts the single sync cursor row when it is missing.
pub(crate) fn ensure_sync_state(conn: &Connection) -> Result<()> {
    conn.execute(
        "INSERT INTO sync_state (id, last_seq, updated_at) VALUES (1, 0, ?1)
         ON CONFLICT(id) DO NOTHING",
        [now_iso(conn)?],
    )?;
    Ok(())
}
