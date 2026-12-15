//! One sync pass: bootstrap, push and pull.
//!
//! [`SyncRunner`] owns the order; [`SyncApi`] owns the transport, so the HTTP
//! client stays replaceable and the engine is testable against a fake server.
//! The runner never logs: errors carry a status and a bounded excerpt, never
//! the bearer token or a request body.
//!
//! Order matters. Bootstrap is only safe before any local write exists, so it
//! runs first and only for a mirror that never bootstrapped with an empty
//! outbox. Pushing before pulling means the pull page that follows already
//! contains the change the server produced for this device's own mutation, so
//! the mirror and the cursor stay consistent.

use std::fmt;
use std::str::FromStr;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::bootstrap::BootstrapSnapshot;
use super::push::{AppliedPush, PushConflict};
use super::{Entity, LocalStore, MutationOp, PendingMutation, RemoteChange, StoreError};

/// The largest push batch the API accepts.
pub const PUSH_BATCH: u32 = 100;
/// The pull page size this engine asks for.
pub const PULL_PAGE: u32 = 200;
/// The longest excerpt of an error body or message kept in a [`SyncError`].
const MAX_ERROR_DETAIL: usize = 200;

/// A sync operation that could not complete.
#[derive(Debug)]
pub enum SyncError {
    /// The local store rejected a read or a write.
    Store(StoreError),
    /// The server answered outside the 2xx range.
    Status { status: u16, body: String },
    /// No response was received.
    Transport(String),
    /// A response body was not the JSON this build expects.
    Decode(String),
    /// The request cannot be sent as built.
    Request(String),
    /// An upload pushed mutations the server refused, so the mirror was kept.
    UploadConflict { conflicts: usize },
}

impl fmt::Display for SyncError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            SyncError::Store(error) => write!(formatter, "local store error: {error}"),
            SyncError::Status { status, body } => {
                write!(
                    formatter,
                    "sync request failed with status {status}: {body}"
                )
            }
            SyncError::Transport(message) => write!(formatter, "sync transport error: {message}"),
            SyncError::Decode(message) => {
                write!(formatter, "sync response could not be decoded: {message}")
            }
            SyncError::Request(message) => write!(formatter, "invalid sync request: {message}"),
            SyncError::UploadConflict { conflicts } => write!(
                formatter,
                "the upload stopped because {conflicts} mutation(s) were refused by the server; the local ledger and profile were kept"
            ),
        }
    }
}

impl std::error::Error for SyncError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            SyncError::Store(error) => Some(error),
            _ => None,
        }
    }
}

impl From<StoreError> for SyncError {
    fn from(error: StoreError) -> Self {
        SyncError::Store(error)
    }
}

/// A single-line excerpt of at most [`MAX_ERROR_DETAIL`] characters.
///
/// Control characters become spaces so a body cannot forge log lines, and the
/// ellipsis counts inside the limit.
pub(crate) fn bounded(text: &str) -> String {
    let normalized: String = text
        .chars()
        .map(|character| {
            if character.is_control() {
                ' '
            } else {
                character
            }
        })
        .collect();
    let normalized = normalized.trim();
    if normalized.chars().count() <= MAX_ERROR_DETAIL {
        return normalized.to_string();
    }
    let mut excerpt: String = normalized.chars().take(MAX_ERROR_DETAIL - 3).collect();
    excerpt.push_str("...");
    excerpt
}

/// One queued mutation as the push endpoint receives it.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct PushMutation {
    pub mutation_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub client_id: Option<String>,
    pub entity: String,
    pub entity_id: String,
    pub op: String,
    pub base_version: i64,
    pub payload: Value,
}

impl PushMutation {
    fn from_pending(pending: &PendingMutation) -> Self {
        Self {
            mutation_id: pending.mutation_id.clone(),
            client_id: None,
            entity: pending.entity.as_str().to_string(),
            entity_id: pending.entity_id.clone(),
            op: pending.op.as_str().to_string(),
            base_version: pending.base_version,
            payload: pending.payload.clone(),
        }
    }
}

/// The `POST /v1/sync/push` body.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct PushRequest {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub device_id: Option<String>,
    pub mutations: Vec<PushMutation>,
}

impl PushRequest {
    /// Builds a request from pending mutations, already limited by the store.
    pub fn from_pending(pending: &[PendingMutation], device_id: Option<String>) -> Self {
        Self {
            device_id,
            mutations: pending.iter().map(PushMutation::from_pending).collect(),
        }
    }
}

/// One mutation the server applied.
#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct AppliedMutation {
    pub mutation_id: String,
    pub entity_id: String,
    /// The server version the mutation produced.
    pub version: i64,
    #[serde(default)]
    pub seq: Option<i64>,
    #[serde(default)]
    pub duplicate: bool,
}

/// One mutation the server refused.
#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct ConflictEntry {
    pub mutation_id: String,
    #[serde(default)]
    pub server_version: Option<i64>,
    #[serde(default)]
    pub server_payload: Option<Value>,
    pub reason: String,
}

/// The `POST /v1/sync/push` response.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
pub struct PushResponse {
    #[serde(default)]
    pub applied: Vec<AppliedMutation>,
    #[serde(default)]
    pub conflicts: Vec<ConflictEntry>,
    #[serde(default)]
    pub next_seq: i64,
}

/// One change from `GET /v1/sync/pull`.
#[derive(Debug, Clone, PartialEq, Deserialize)]
pub struct PullChange {
    pub seq: i64,
    pub entity: String,
    pub entity_id: String,
    pub op: String,
    pub version: i64,
    pub payload: Value,
    #[serde(default)]
    pub deleted_at: Option<String>,
}

impl PullChange {
    fn to_remote(&self) -> Result<RemoteChange, SyncError> {
        Ok(RemoteChange {
            seq: self.seq,
            entity: Entity::from_str(&self.entity)
                .map_err(|error| SyncError::Decode(error.to_string()))?,
            entity_id: self.entity_id.clone(),
            op: MutationOp::from_str(&self.op)
                .map_err(|error| SyncError::Decode(error.to_string()))?,
            version: self.version,
            payload: self.payload.clone(),
        })
    }
}

/// The `GET /v1/sync/pull` response.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
pub struct PullResponse {
    #[serde(default)]
    pub changes: Vec<PullChange>,
    #[serde(default)]
    pub next_seq: i64,
    #[serde(default)]
    pub has_more: bool,
}

/// The `GET /v1/sync/bootstrap` response.
///
/// Every field is required: a 2xx body that is not a complete bootstrap snapshot
/// must fail to decode before the destructive local replacement runs.
#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
pub struct BootstrapResponse {
    pub accounts: Vec<Value>,
    pub categories: Vec<Value>,
    pub transactions: Vec<Value>,
    pub subscriptions: Vec<Value>,
    pub budgets: Vec<Value>,
    pub goals: Vec<Value>,
    pub fx_rates: Vec<Value>,
    pub last_seq: i64,
}

impl From<BootstrapResponse> for BootstrapSnapshot {
    fn from(response: BootstrapResponse) -> Self {
        Self {
            accounts: response.accounts,
            categories: response.categories,
            transactions: response.transactions,
            subscriptions: response.subscriptions,
            budgets: response.budgets,
            goals: response.goals,
            fx_rates: response.fx_rates,
            last_seq: response.last_seq,
        }
    }
}

/// The three requests one sync pass needs.
pub trait SyncApi {
    /// Fetches the whole mirror for a user that never bootstrapped.
    fn bootstrap(&mut self) -> Result<BootstrapResponse, SyncError>;
    /// Sends one push batch.
    fn push(&mut self, request: &PushRequest) -> Result<PushResponse, SyncError>;
    /// Fetches the changes after `since`.
    fn pull(&mut self, since: i64, limit: u32) -> Result<PullResponse, SyncError>;
}

/// What one completed sync pass did.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SyncSummary {
    pub bootstrapped: bool,
    pub pushed: usize,
    pub pulled: usize,
    pub conflicts: usize,
}

/// Runs one sync pass against a [`SyncApi`] and a [`LocalStore`].
pub struct SyncRunner<'a, A: SyncApi> {
    api: &'a mut A,
    store: &'a mut LocalStore,
}

impl<'a, A: SyncApi> SyncRunner<'a, A> {
    pub fn new(api: &'a mut A, store: &'a mut LocalStore) -> Self {
        Self { api, store }
    }

    /// Bootstraps when needed, pushes until the outbox is empty and pulls until
    /// the server reports no more pages.
    pub fn run(&mut self) -> Result<SyncSummary, SyncError> {
        let mut summary = SyncSummary::default();
        if !self.store.bootstrap_done()? && self.store.pending_count()? == 0 {
            let snapshot = self.api.bootstrap()?.into();
            self.store.replace_from_bootstrap(&snapshot)?;
            summary.bootstrapped = true;
        }
        self.push_pending(&mut summary)?;
        self.pull_changes(&mut summary)?;
        Ok(summary)
    }

    /// Uploads a never-synced local ledger to an empty server account.
    ///
    /// The outbox is pushed first, in bounded batches, and only then is the
    /// server snapshot downloaded: a bootstrap first would replace the local
    /// rows the queued mutations target with the empty server snapshot. Once
    /// every mutation is applied the outbox is empty, which is the precondition
    /// the bootstrap replacement requires.
    pub fn upload(&mut self) -> Result<SyncSummary, SyncError> {
        let mut summary = SyncSummary::default();
        self.push_pending(&mut summary)?;
        // A refused mutation is in the conflict list now. Bootstrapping would
        // replace the mirror, including the row the server rejected, so the
        // upload stops here and the local ledger stays exactly as it is.
        if summary.conflicts > 0 {
            return Err(SyncError::UploadConflict {
                conflicts: summary.conflicts,
            });
        }
        let snapshot = self.api.bootstrap()?.into();
        self.store.replace_from_bootstrap(&snapshot)?;
        summary.bootstrapped = true;
        self.pull_changes(&mut summary)?;
        Ok(summary)
    }

    fn push_pending(&mut self, summary: &mut SyncSummary) -> Result<(), SyncError> {
        loop {
            let pending = self.store.pending_mutations(PUSH_BATCH)?;
            if pending.is_empty() {
                return Ok(());
            }
            let request = PushRequest::from_pending(&pending, None);
            let response = self.api.push(&request)?;
            let applied = response
                .applied
                .iter()
                .map(|entry| AppliedPush {
                    mutation_id: entry.mutation_id.clone(),
                    entity_id: entry.entity_id.clone(),
                    version: entry.version,
                })
                .collect::<Vec<_>>();
            let conflicts = response
                .conflicts
                .iter()
                .map(|entry| PushConflict {
                    mutation_id: entry.mutation_id.clone(),
                    server_version: entry.server_version,
                    server_payload: entry.server_payload.clone(),
                    reason: entry.reason.clone(),
                })
                .collect::<Vec<_>>();
            let outcome = self.store.apply_push_result(&applied, &conflicts)?;
            summary.pushed += outcome.applied;
            summary.conflicts += outcome.conflicts;
            if outcome.applied == 0 && outcome.conflicts == 0 {
                // A server that accepts nothing and reports nothing would keep
                // the same batch queued forever; end the pass instead.
                return Ok(());
            }
        }
    }

    fn pull_changes(&mut self, summary: &mut SyncSummary) -> Result<(), SyncError> {
        let mut since = self.store.last_seq()?;
        loop {
            let page = self.api.pull(since, PULL_PAGE)?;
            let next_seq = page.next_seq;
            let changes = page
                .changes
                .iter()
                .map(PullChange::to_remote)
                .collect::<std::result::Result<Vec<RemoteChange>, SyncError>>()?;
            self.store.apply_batch(&changes, next_seq)?;
            summary.pulled += changes.len();
            if !page.has_more || next_seq <= since {
                return Ok(());
            }
            since = next_seq;
        }
    }
}
