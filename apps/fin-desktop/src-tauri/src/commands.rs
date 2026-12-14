//! Tauri command layer over the native local store.
//!
//! The shell manages exactly one [`LocalState`]: a [`LocalStore`] behind a
//! `Mutex`, or nothing when the database could not open at startup. Every
//! `#[tauri::command]` function is a thin wrapper over a [`LocalState`] method
//! so the tests drive the same code the webview invokes.
//!
//! The layer stores no credential. `local_sync` receives the base URL and the
//! access token per call, hands them to a `SyncHttpClient` built inside that
//! call and drops them when it returns; no error message and no `Debug`
//! rendering ever contains the token.
//!
//! Command names are the Rust function names and arguments keep Tauri's default
//! camelCase binding, so the webview calls e.g.
//! `invoke("local_sync", { baseUrl, accessToken })`.
//!
//! The read commands are declared `async` even though their bodies are
//! synchronous, so a call that waits on the store mutex while a sync pass holds
//! it cannot block the window's main thread.

use std::fmt;
use std::str::FromStr;
use std::sync::{Arc, Mutex, MutexGuard};

use fin_desktop_local::{
    Conflict, Entity, LocalStore, LocalWrite, LocalWriteRequest, MutationOp, StoreError, SyncApi,
    SyncError, SyncHttpClient, SyncRunner, SyncSummary, LIST_LIMIT,
};
use serde::ser::Serializer;
use serde::Serialize;
use serde_json::{Map, Value};
use uuid::Uuid;

/// The `local_status` response.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
pub struct LocalStatus {
    /// Queued mutations waiting for the next push.
    pub pending: i64,
    /// Unresolved conflicts waiting for the conflict UI.
    pub conflicts: i64,
    /// The last server sequence the mirror applied.
    pub last_seq: i64,
    /// Whether a bootstrap ever replaced the mirror.
    pub bootstrap_done: bool,
}

/// One pending conflict as the webview reads it.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct ConflictView {
    pub mutation_id: String,
    pub entity: String,
    pub entity_id: String,
    pub op: String,
    pub base_version: i64,
    pub server_version: Option<i64>,
    pub server_payload: Option<Value>,
    pub reason: String,
    pub created_at: String,
}

impl From<Conflict> for ConflictView {
    fn from(conflict: Conflict) -> Self {
        Self {
            mutation_id: conflict.mutation_id,
            entity: conflict.entity.as_str().to_string(),
            entity_id: conflict.entity_id,
            op: conflict.op.as_str().to_string(),
            base_version: conflict.base_version,
            server_version: conflict.server_version,
            server_payload: conflict.server_payload,
            reason: conflict.reason,
            created_at: conflict.created_at,
        }
    }
}

/// The `local_sync` response: the [`SyncSummary`] fields as JSON.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize)]
pub struct SyncReport {
    pub bootstrapped: bool,
    pub pushed: usize,
    pub pulled: usize,
    pub conflicts: usize,
}

impl From<SyncSummary> for SyncReport {
    fn from(summary: SyncSummary) -> Self {
        Self {
            bootstrapped: summary.bootstrapped,
            pushed: summary.pushed,
            pulled: summary.pulled,
            conflicts: summary.conflicts,
        }
    }
}

/// The `local_create`, `local_update` and `local_delete` response.
///
/// The webview reads camelCase keys: `entityId`, `mutationId` and `version`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WriteResult {
    /// The mirror row id; a create generates it when the payload has none.
    pub entity_id: String,
    /// The pending mutation, either new or coalesced into the existing one.
    pub mutation_id: String,
    /// The optimistic version the mirror row now carries.
    pub version: i64,
}

impl From<LocalWrite> for WriteResult {
    fn from(write: LocalWrite) -> Self {
        Self {
            entity_id: write.entity_id,
            mutation_id: write.mutation_id,
            version: write.version,
        }
    }
}

/// What a command can fail with.
///
/// The variants are the typed part the Rust tests assert on; the webview
/// receives the `Display` form as a plain string, so a command rejection is a
/// stable message instead of a serialized internal error.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CommandError {
    /// No store was opened at startup; the window still runs.
    Unavailable,
    /// A store query failed.
    Store(String),
    /// The requested entity is not one of the six synced entities.
    UnknownEntity(String),
    /// The entity has no active mirror row with that id.
    MissingRow { entity: String, entity_id: String },
    /// The write payload is not a valid document for that entity.
    InvalidPayload(String),
    /// The mutation id names no pending conflict.
    UnknownConflict(String),
    /// The sync request could not be built or did not complete.
    Sync(String),
}

impl fmt::Display for CommandError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CommandError::Unavailable => write!(
                formatter,
                "the local store is unavailable; the desktop shell started without local data"
            ),
            CommandError::Store(message) => write!(formatter, "local store error: {message}"),
            CommandError::UnknownEntity(entity) => {
                write!(formatter, "unsupported entity: {entity}")
            }
            CommandError::MissingRow { entity, entity_id } => {
                write!(formatter, "no active {entity} row with id {entity_id}")
            }
            CommandError::InvalidPayload(message) => {
                write!(formatter, "invalid write payload: {message}")
            }
            CommandError::UnknownConflict(mutation_id) => {
                write!(formatter, "no pending conflict for mutation {mutation_id}")
            }
            CommandError::Sync(message) => write!(formatter, "sync failed: {message}"),
        }
    }
}

impl std::error::Error for CommandError {}

impl Serialize for CommandError {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: Serializer,
    {
        serializer.serialize_str(&self.to_string())
    }
}

impl From<StoreError> for CommandError {
    fn from(error: StoreError) -> Self {
        match error {
            StoreError::UnsupportedEntity(entity) => CommandError::UnknownEntity(entity),
            StoreError::MissingRow { entity, entity_id } => {
                CommandError::MissingRow { entity, entity_id }
            }
            StoreError::InvalidPayload(message) => CommandError::InvalidPayload(message),
            other => CommandError::Store(other.to_string()),
        }
    }
}

impl From<SyncError> for CommandError {
    fn from(error: SyncError) -> Self {
        CommandError::Sync(error.to_string())
    }
}

/// The one managed state of the shell.
///
/// Cloning the state clones an `Arc`, which is what lets `local_sync` move the
/// store handle into a blocking task. A state built by [`LocalState::unavailable`]
/// holds no store and answers every command with [`CommandError::Unavailable`]
/// instead of panicking the window.
#[derive(Clone)]
pub struct LocalState {
    store: Option<Arc<Mutex<LocalStore>>>,
}

impl LocalState {
    /// Wraps a store the shell opened.
    pub fn new(store: LocalStore) -> Self {
        Self {
            store: Some(Arc::new(Mutex::new(store))),
        }
    }

    /// A state whose database never opened.
    pub fn unavailable() -> Self {
        Self { store: None }
    }

    fn lock(&self) -> Result<MutexGuard<'_, LocalStore>, CommandError> {
        match self.store.as_ref() {
            Some(store) => store
                .lock()
                .map_err(|_| CommandError::Store("the local store lock is poisoned".to_string())),
            None => Err(CommandError::Unavailable),
        }
    }

    /// Reads the status counters.
    pub fn status(&self) -> Result<LocalStatus, CommandError> {
        let store = self.lock()?;
        Ok(LocalStatus {
            pending: store.pending_count()?,
            conflicts: store.conflict_count()?,
            last_seq: store.last_seq()?,
            bootstrap_done: store.bootstrap_done()?,
        })
    }

    /// Reads the active rows of one entity, bounded by [`LIST_LIMIT`].
    pub fn list(&self, entity: &str) -> Result<Vec<Value>, CommandError> {
        self.list_limited(entity, LIST_LIMIT)
    }

    /// [`Self::list`] with an explicit cap.
    pub fn list_limited(&self, entity: &str, limit: u32) -> Result<Vec<Value>, CommandError> {
        let entity = Entity::from_str(entity)?;
        Ok(self.lock()?.list_active_limited(entity, limit)?)
    }

    /// Reads one mirror row by entity and id.
    ///
    /// The row comes back exactly as the mirror stores it, tombstones included:
    /// the offline write path reads back the row a local write produced, and the
    /// web layer decides what to project. An id the mirror never stored answers
    /// `None`, not an error.
    pub fn get(&self, entity: &str, entity_id: &str) -> Result<Option<Value>, CommandError> {
        let entity = Entity::from_str(entity)?;
        Ok(self.lock()?.entity_json(entity, entity_id)?)
    }

    /// Reads the pending conflicts, oldest first.
    ///
    /// Every pending conflict is returned: a refused mutation is rare, and a
    /// cap here would let the list disagree with `local_status.conflicts`.
    pub fn conflicts(&self) -> Result<Vec<ConflictView>, CommandError> {
        let store = self.lock()?;
        let conflicts = store.conflicts(u32::MAX)?;
        Ok(conflicts.into_iter().map(ConflictView::from).collect())
    }

    /// Resolves one pending conflict.
    pub fn resolve_conflict(&self, mutation_id: &str) -> Result<(), CommandError> {
        let mut store = self.lock()?;
        match store.resolve_conflict(mutation_id) {
            Ok(true) => Ok(()),
            Ok(false) => Err(CommandError::UnknownConflict(mutation_id.to_string())),
            // A value that is not a UUID cannot name a stored conflict.
            Err(StoreError::InvalidMutation(_)) => {
                Err(CommandError::UnknownConflict(mutation_id.to_string()))
            }
            Err(error) => Err(CommandError::from(error)),
        }
    }

    /// Writes a new row and queues its create in one transaction.
    ///
    /// A payload without an `id` gets a fresh UUIDv7 id, which is written back
    /// into the document the store applies so the mirror row and the result
    /// carry the same id.
    pub fn create(&self, entity: &str, payload: Value) -> Result<WriteResult, CommandError> {
        let entity = Entity::from_str(entity)?;
        let mut payload = payload_object(payload)?;
        let entity_id = match payload.get("id") {
            None | Some(Value::Null) => {
                let id = Uuid::now_v7().to_string();
                payload.insert("id".to_string(), Value::String(id.clone()));
                id
            }
            Some(Value::String(value)) => canonical_write_id(value)?,
            Some(_) => {
                return Err(CommandError::InvalidPayload(
                    "the id field must be a string".to_string(),
                ))
            }
        };
        let mut store = self.lock()?;
        let write = store.apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Create,
            entity_id,
            payload: Value::Object(payload),
        })?;
        Ok(WriteResult::from(write))
    }

    /// Applies one optimistic edit to an active row and queues it.
    pub fn update(
        &self,
        entity: &str,
        entity_id: &str,
        payload: Value,
    ) -> Result<WriteResult, CommandError> {
        let entity = Entity::from_str(entity)?;
        let mut store = self.lock()?;
        let write = store.apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Update,
            entity_id: entity_id.to_string(),
            payload,
        })?;
        Ok(WriteResult::from(write))
    }

    /// Writes a tombstone on an active row and queues the delete.
    pub fn delete(&self, entity: &str, entity_id: &str) -> Result<WriteResult, CommandError> {
        let entity = Entity::from_str(entity)?;
        let mut store = self.lock()?;
        let write = store.apply_local_write(LocalWriteRequest {
            entity,
            op: MutationOp::Delete,
            entity_id: entity_id.to_string(),
            payload: Value::Object(Map::new()),
        })?;
        Ok(WriteResult::from(write))
    }

    /// Runs one sync pass against the API at `base_url`.
    pub fn sync(&self, base_url: &str, access_token: &str) -> Result<SyncReport, CommandError> {
        let mut api = SyncHttpClient::new(base_url, access_token)?;
        self.sync_with(&mut api)
    }

    /// Runs one sync pass against any [`SyncApi`].
    pub fn sync_with<A: SyncApi>(&self, api: &mut A) -> Result<SyncReport, CommandError> {
        let mut store = self.lock()?;
        let summary = SyncRunner::new(api, &mut store).run()?;
        Ok(SyncReport::from(summary))
    }
}

fn payload_object(payload: Value) -> Result<Map<String, Value>, CommandError> {
    match payload {
        Value::Object(map) => Ok(map),
        _ => Err(CommandError::InvalidPayload(
            "the write payload must be a JSON object".to_string(),
        )),
    }
}

fn canonical_write_id(value: &str) -> Result<String, CommandError> {
    Uuid::parse_str(value)
        .map(|id| id.to_string())
        .map_err(|error| {
            CommandError::InvalidPayload(format!("the id field is not a UUID: {error}"))
        })
}

/// `local_status`: the outbox and conflict counts plus the cursor.
#[tauri::command(async)]
pub fn local_status(state: tauri::State<'_, LocalState>) -> Result<LocalStatus, CommandError> {
    state.status()
}

/// `local_list`: active rows of one entity as JSON objects.
#[tauri::command(async)]
pub fn local_list(
    state: tauri::State<'_, LocalState>,
    entity: String,
) -> Result<Vec<Value>, CommandError> {
    state.list(&entity)
}

/// `local_get`: one mirror row by entity and id, or null when it is absent.
#[tauri::command(async)]
pub fn local_get(
    state: tauri::State<'_, LocalState>,
    entity: String,
    entity_id: String,
) -> Result<Option<Value>, CommandError> {
    state.get(&entity, &entity_id)
}

/// `local_conflicts`: the pending conflicts, oldest first.
#[tauri::command(async)]
pub fn local_conflicts(
    state: tauri::State<'_, LocalState>,
) -> Result<Vec<ConflictView>, CommandError> {
    state.conflicts()
}

/// `local_resolve_conflict`: marks one pending conflict resolved.
#[tauri::command(async)]
pub fn local_resolve_conflict(
    state: tauri::State<'_, LocalState>,
    mutation_id: String,
) -> Result<(), CommandError> {
    state.resolve_conflict(&mutation_id)
}

/// `local_create`: writes a new local row and queues its create.
#[tauri::command(async)]
pub fn local_create(
    state: tauri::State<'_, LocalState>,
    entity: String,
    payload: Value,
) -> Result<WriteResult, CommandError> {
    state.create(&entity, payload)
}

/// `local_update`: applies one optimistic edit and queues it.
#[tauri::command(async)]
pub fn local_update(
    state: tauri::State<'_, LocalState>,
    entity: String,
    entity_id: String,
    payload: Value,
) -> Result<WriteResult, CommandError> {
    state.update(&entity, &entity_id, payload)
}

/// `local_delete`: writes a tombstone and queues the delete.
#[tauri::command(async)]
pub fn local_delete(
    state: tauri::State<'_, LocalState>,
    entity: String,
    entity_id: String,
) -> Result<WriteResult, CommandError> {
    state.delete(&entity, &entity_id)
}

/// `local_sync`: one sync pass, run off the UI thread.
#[tauri::command]
pub async fn local_sync(
    state: tauri::State<'_, LocalState>,
    base_url: String,
    access_token: String,
) -> Result<SyncReport, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.sync(&base_url, &access_token))
        .await
        .map_err(|error| CommandError::Sync(format!("the sync task did not finish: {error}")))?
}

#[cfg(test)]
mod tests {
    use std::collections::VecDeque;
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    use fin_desktop_local::{
        AppliedPush, BootstrapResponse, BootstrapSnapshot, ConflictEntry, EnqueueOutcome,
        MutationOp, NewMutation, PendingMutation, PullResponse, PushConflict, PushRequest,
        PushResponse, RemoteChange, SyncApi, SyncError,
    };
    use serde_json::json;

    use super::*;

    const ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000001";
    const OTHER_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000002";
    const TIE_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000009";
    const GONE_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000010";
    const CATEGORY_ID: &str = "0194f0a0-0000-7000-8000-000000000003";
    const TOKEN: &str = "s3cr3t-access-token-0123456789";

    static NEXT: AtomicU64 = AtomicU64::new(0);

    /// A temporary directory that removes itself, and its WAL files, on drop.
    struct TempDir {
        path: PathBuf,
    }

    impl TempDir {
        fn new(label: &str) -> Self {
            let path = std::env::temp_dir().join(format!(
                "fin-desktop-commands-{}-{label}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir_all(&path).expect("the temporary directory must be creatable");
            Self { path }
        }

        fn db(&self) -> PathBuf {
            self.path.join("fin.db")
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn account_payload(id: &str, name: &str, created_at: &str) -> Value {
        json!({
            "id": id,
            "name": name,
            "type": "checking",
            "currency": "EUR",
            "institution": null,
            "opening_balance_minor": 1_000,
            "archived_at": null,
            "version": 1,
            "created_at": created_at,
            "updated_at": created_at,
            "deleted_at": null
        })
    }

    fn account_change(seq: i64, id: &str, name: &str, created_at: &str) -> RemoteChange {
        RemoteChange {
            seq,
            entity: Entity::Account,
            entity_id: id.to_string(),
            op: MutationOp::Create,
            version: 1,
            payload: account_payload(id, name, created_at),
        }
    }

    fn queue(
        store: &mut LocalStore,
        entity: Entity,
        entity_id: &str,
        op: MutationOp,
        base_version: i64,
        payload: Value,
    ) -> String {
        let outcome = store
            .enqueue(NewMutation {
                entity,
                entity_id: entity_id.to_string(),
                op,
                base_version,
                payload,
            })
            .expect("the mutation must queue");
        let EnqueueOutcome::Queued { mutation_id, .. } = outcome else {
            panic!("the mutation must queue, got {outcome:?}");
        };
        mutation_id
    }

    fn bootstrapped_store(dir: &TempDir) -> LocalStore {
        let mut store = LocalStore::open(dir.db()).expect("open");
        store
            .replace_from_bootstrap(&BootstrapSnapshot::default())
            .expect("the fixture store must bootstrap");
        store
    }

    #[derive(Debug, Default)]
    struct FakeApi {
        bootstrap: Option<BootstrapResponse>,
        pushes: VecDeque<PushResponse>,
        pulls: VecDeque<PullResponse>,
        pushed_batches: Vec<usize>,
    }

    impl SyncApi for FakeApi {
        fn bootstrap(&mut self) -> Result<BootstrapResponse, SyncError> {
            Ok(self.bootstrap.take().unwrap_or_default())
        }

        fn push(&mut self, request: &PushRequest) -> Result<PushResponse, SyncError> {
            self.pushed_batches.push(request.mutations.len());
            Ok(self.pushes.pop_front().unwrap_or_default())
        }

        fn pull(&mut self, since: i64, _limit: u32) -> Result<PullResponse, SyncError> {
            Ok(self.pulls.pop_front().unwrap_or(PullResponse {
                next_seq: since,
                ..PullResponse::default()
            }))
        }
    }

    #[test]
    fn status_reports_the_counts_the_cursor_and_the_bootstrap_flag() {
        let dir = TempDir::new("status");
        let mut store = LocalStore::open(dir.db()).expect("open");
        store
            .replace_from_bootstrap(&BootstrapSnapshot {
                last_seq: 7,
                ..BootstrapSnapshot::default()
            })
            .expect("bootstrap");

        let applied = queue(
            &mut store,
            Entity::Account,
            ACCOUNT_ID,
            MutationOp::Create,
            0,
            account_payload(ACCOUNT_ID, "Applied", "2026-12-01T00:00:00.000Z"),
        );
        let refused = queue(
            &mut store,
            Entity::Category,
            CATEGORY_ID,
            MutationOp::Create,
            0,
            json!({
                "id": CATEGORY_ID,
                "parent_id": null,
                "name": "Food",
                "kind": "expense",
                "color": null,
                "version": 1,
                "created_at": "2026-12-01T00:00:00.000Z",
                "updated_at": "2026-12-01T00:00:00.000Z",
                "deleted_at": null
            }),
        );
        let pending = queue(
            &mut store,
            Entity::Account,
            OTHER_ACCOUNT_ID,
            MutationOp::Create,
            0,
            account_payload(OTHER_ACCOUNT_ID, "Pending", "2026-12-01T00:00:00.000Z"),
        );
        store
            .apply_push_result(
                &[AppliedPush {
                    mutation_id: applied,
                    entity_id: ACCOUNT_ID.to_string(),
                    version: 1,
                }],
                &[PushConflict {
                    mutation_id: refused,
                    server_version: Some(3),
                    server_payload: Some(json!({ "name": "Theirs" })),
                    reason: "version_conflict".to_string(),
                }],
            )
            .expect("apply");
        assert!(!pending.is_empty());

        let state = LocalState::new(store);
        let status = state.status().expect("status");
        assert_eq!(
            status,
            LocalStatus {
                pending: 1,
                conflicts: 1,
                last_seq: 7,
                bootstrap_done: true,
            }
        );
        assert_eq!(
            serde_json::to_value(status).expect("serialize"),
            json!({
                "pending": 1,
                "conflicts": 1,
                "last_seq": 7,
                "bootstrap_done": true
            }),
            "the webview contract is the LocalStatus field names"
        );
    }

    #[test]
    fn an_unavailable_store_answers_every_command_with_a_typed_error() {
        let state = LocalState::unavailable();

        assert_eq!(state.status(), Err(CommandError::Unavailable));
        assert_eq!(state.list("account"), Err(CommandError::Unavailable));
        assert_eq!(
            state.get("account", ACCOUNT_ID),
            Err(CommandError::Unavailable)
        );
        assert_eq!(state.conflicts(), Err(CommandError::Unavailable));
        assert_eq!(
            state.resolve_conflict(ACCOUNT_ID),
            Err(CommandError::Unavailable)
        );
        assert_eq!(
            state.sync("https://fin.example.test", TOKEN),
            Err(CommandError::Unavailable)
        );
        let payload = json!({ "name": "Everyday", "type": "checking", "currency": "EUR" });
        assert_eq!(
            state.create("account", payload.clone()),
            Err(CommandError::Unavailable)
        );
        assert_eq!(
            state.update("account", ACCOUNT_ID, payload),
            Err(CommandError::Unavailable)
        );
        assert_eq!(
            state.delete("account", ACCOUNT_ID),
            Err(CommandError::Unavailable)
        );

        let message = CommandError::Unavailable.to_string();
        assert!(
            message.contains("unavailable"),
            "the error must name the cause, got: {message}"
        );
        assert_eq!(
            serde_json::to_value(CommandError::Unavailable).expect("serialize"),
            json!(message),
            "a command error reaches the webview as a plain string"
        );
        assert!(
            !message.contains(TOKEN),
            "the error must not echo the token: {message}"
        );
    }

    #[test]
    fn list_returns_active_rows_ordered_by_creation_time_and_id() {
        let dir = TempDir::new("list");
        let mut store = LocalStore::open(dir.db()).expect("open");
        let mut removed = account_payload(GONE_ACCOUNT_ID, "Removed", "2026-12-01T00:00:00.000Z");
        removed["deleted_at"] = json!("2026-12-12T00:00:00.000Z");
        store
            .apply_batch(
                &[
                    account_change(1, ACCOUNT_ID, "Late", "2026-12-02T00:00:00.000Z"),
                    account_change(2, OTHER_ACCOUNT_ID, "Early B", "2026-12-01T00:00:00.000Z"),
                    account_change(3, TIE_ACCOUNT_ID, "Early A", "2026-12-01T00:00:00.000Z"),
                    RemoteChange {
                        seq: 4,
                        entity: Entity::Account,
                        entity_id: GONE_ACCOUNT_ID.to_string(),
                        op: MutationOp::Delete,
                        version: 2,
                        payload: removed,
                    },
                ],
                4,
            )
            .expect("seed");
        let state = LocalState::new(store);

        let rows = state.list("account").expect("list");
        let ids: Vec<&str> = rows
            .iter()
            .map(|row| row["id"].as_str().expect("every row has an id"))
            .collect();
        assert_eq!(
            ids,
            vec![OTHER_ACCOUNT_ID, TIE_ACCOUNT_ID, ACCOUNT_ID],
            "rows must be ordered by created_at, then id"
        );
        assert_eq!(rows[2]["name"], json!("Late"));
        assert_eq!(rows[2]["opening_balance_minor"], json!(1_000));
        assert!(
            rows.iter().all(|row| row["deleted_at"].is_null()),
            "tombstones must stay out of the list: {rows:?}"
        );
        assert!(
            state.list("category").expect("empty list").is_empty(),
            "an untouched entity must list no rows"
        );
    }

    #[test]
    fn list_rejects_an_unknown_entity_and_leaves_the_store_readable() {
        let dir = TempDir::new("list-unknown");
        let mut store = LocalStore::open(dir.db()).expect("open");
        store
            .apply_batch(
                &[account_change(
                    1,
                    ACCOUNT_ID,
                    "Everyday",
                    "2026-12-01T00:00:00.000Z",
                )],
                1,
            )
            .expect("seed");
        let state = LocalState::new(store);

        let error = state
            .list("invoice")
            .expect_err("an unknown entity must be rejected");
        assert_eq!(error, CommandError::UnknownEntity("invoice".to_string()));
        assert!(
            error.to_string().contains("unsupported entity"),
            "unexpected message: {error}"
        );

        assert_eq!(
            state.list("account").expect("the store still reads").len(),
            1
        );
    }

    #[test]
    fn list_is_bounded_by_the_requested_limit() {
        let dir = TempDir::new("list-limit");
        let mut store = LocalStore::open(dir.db()).expect("open");
        store
            .apply_batch(
                &[
                    account_change(1, ACCOUNT_ID, "One", "2026-12-01T00:00:00.000Z"),
                    account_change(2, OTHER_ACCOUNT_ID, "Two", "2026-12-02T00:00:00.000Z"),
                    account_change(3, TIE_ACCOUNT_ID, "Three", "2026-12-03T00:00:00.000Z"),
                ],
                3,
            )
            .expect("seed");
        let state = LocalState::new(store);

        assert_eq!(state.list_limited("account", 2).expect("list").len(), 2);
        assert_eq!(state.list("account").expect("list").len(), 3);
    }

    #[test]
    fn conflicts_are_listed_as_views_and_resolved_by_id() {
        let dir = TempDir::new("conflicts");
        let mut store = LocalStore::open(dir.db()).expect("open");
        let first = queue(
            &mut store,
            Entity::Account,
            ACCOUNT_ID,
            MutationOp::Create,
            0,
            account_payload(ACCOUNT_ID, "Mine", "2026-12-01T00:00:00.000Z"),
        );
        let second = queue(
            &mut store,
            Entity::Category,
            CATEGORY_ID,
            MutationOp::Create,
            0,
            json!({
                "id": CATEGORY_ID,
                "parent_id": null,
                "name": "Food",
                "kind": "expense",
                "color": null,
                "version": 1,
                "created_at": "2026-12-01T00:00:00.000Z",
                "updated_at": "2026-12-01T00:00:00.000Z",
                "deleted_at": null
            }),
        );
        store
            .apply_push_result(
                &[],
                &[
                    PushConflict {
                        mutation_id: first.clone(),
                        server_version: Some(3),
                        server_payload: Some(json!({ "name": "Theirs" })),
                        reason: "version_conflict".to_string(),
                    },
                    PushConflict {
                        mutation_id: second.clone(),
                        server_version: None,
                        server_payload: None,
                        reason: "duplicate_external_id".to_string(),
                    },
                ],
            )
            .expect("record the conflicts");
        let state = LocalState::new(store);

        let listed = state.conflicts().expect("conflicts");
        assert_eq!(listed.len(), 2);
        let view = listed
            .iter()
            .find(|conflict| conflict.mutation_id == first)
            .expect("the first conflict must be listed");
        assert_eq!(view.entity, "account");
        assert_eq!(view.entity_id, ACCOUNT_ID);
        assert_eq!(view.op, "create");
        assert_eq!(view.base_version, 0);
        assert_eq!(view.server_version, Some(3));
        assert_eq!(view.server_payload, Some(json!({ "name": "Theirs" })));
        assert_eq!(view.reason, "version_conflict");
        assert!(!view.created_at.is_empty());

        state.resolve_conflict(&first).expect("resolve");
        assert_eq!(state.conflicts().expect("conflicts").len(), 1);
        assert_eq!(state.status().expect("status").conflicts, 1);
    }

    #[test]
    fn resolving_an_unknown_or_malformed_id_is_a_typed_error() {
        let dir = TempDir::new("resolve-unknown");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let unknown = uuid::Uuid::now_v7().to_string();
        for mutation_id in [unknown.as_str(), "not-a-uuid"] {
            let error = state
                .resolve_conflict(mutation_id)
                .expect_err("an unknown conflict must be rejected");
            assert_eq!(
                error,
                CommandError::UnknownConflict(mutation_id.to_string())
            );
        }
        assert_eq!(
            state.status().expect("status"),
            LocalStatus {
                pending: 0,
                conflicts: 0,
                last_seq: 0,
                bootstrap_done: false,
            }
        );
    }

    #[test]
    fn sync_bootstraps_the_mirror_and_reports_the_summary() {
        let dir = TempDir::new("sync-bootstrap");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        let mut api = FakeApi {
            bootstrap: Some(BootstrapResponse {
                accounts: vec![account_payload(
                    ACCOUNT_ID,
                    "Everyday",
                    "2026-12-01T00:00:00.000Z",
                )],
                last_seq: 5,
                ..BootstrapResponse::default()
            }),
            ..FakeApi::default()
        };
        api.pulls.push_back(PullResponse {
            next_seq: 5,
            ..PullResponse::default()
        });

        let report = state
            .sync_with(&mut api)
            .expect("the first sync must finish");
        assert_eq!(
            report,
            SyncReport {
                bootstrapped: true,
                pushed: 0,
                pulled: 0,
                conflicts: 0,
            }
        );
        assert_eq!(
            serde_json::to_value(report).expect("serialize"),
            json!({ "bootstrapped": true, "pushed": 0, "pulled": 0, "conflicts": 0 }),
            "the webview contract is the SyncSummary fields"
        );
        assert!(
            api.pushed_batches.is_empty(),
            "an empty outbox must not push"
        );

        let status = state.status().expect("status");
        assert_eq!(status.last_seq, 5);
        assert!(status.bootstrap_done);
        assert_eq!(status.pending, 0);
        assert_eq!(status.conflicts, 0);
        assert_eq!(state.list("account").expect("list").len(), 1);
    }

    #[test]
    fn sync_moves_a_refused_mutation_into_the_conflict_list() {
        let dir = TempDir::new("sync-conflict");
        let mut store = bootstrapped_store(&dir);
        store
            .apply_batch(
                &[account_change(
                    1,
                    ACCOUNT_ID,
                    "Everyday",
                    "2026-12-01T00:00:00.000Z",
                )],
                1,
            )
            .expect("seed");
        let mutation_id = queue(
            &mut store,
            Entity::Account,
            ACCOUNT_ID,
            MutationOp::Update,
            1,
            json!({ "name": "Mine" }),
        );
        let state = LocalState::new(store);

        let mut api = FakeApi::default();
        api.pushes.push_back(PushResponse {
            applied: Vec::new(),
            conflicts: vec![ConflictEntry {
                mutation_id: mutation_id.clone(),
                server_version: Some(3),
                server_payload: Some(json!({ "name": "Theirs" })),
                reason: "version_conflict".to_string(),
            }],
            next_seq: 3,
        });
        api.pulls.push_back(PullResponse::default());

        let report = state
            .sync_with(&mut api)
            .expect("a conflicted push must finish");
        assert_eq!(
            report,
            SyncReport {
                bootstrapped: false,
                pushed: 0,
                pulled: 0,
                conflicts: 1,
            }
        );
        assert_eq!(api.pushed_batches, vec![1]);

        let status = state.status().expect("status");
        assert_eq!(status.pending, 0);
        assert_eq!(status.conflicts, 1);
        let conflicts = state.conflicts().expect("conflicts");
        assert_eq!(conflicts.len(), 1);
        assert_eq!(conflicts[0].mutation_id, mutation_id);
        assert_eq!(conflicts[0].reason, "version_conflict");
    }

    #[test]
    fn the_sync_work_runs_on_a_blocking_task() {
        let dir = TempDir::new("sync-blocking");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        // The command builds its HTTP client inside `spawn_blocking`; a blocking
        // client built in an async context would panic, so this pins the thread.
        let report = tauri::async_runtime::block_on(async {
            let state = state.clone();
            tauri::async_runtime::spawn_blocking(move || state.sync("http://127.0.0.1:1", TOKEN))
                .await
                .expect("the blocking task must join")
        });

        assert!(
            matches!(report, Err(CommandError::Sync(_))),
            "unexpected result: {report:?}"
        );
        assert!(
            !format!("{report:?}").contains(TOKEN),
            "the token must never surface: {report:?}"
        );
    }
    #[test]
    fn sync_against_a_refused_transport_fails_without_leaking_the_token() {
        let dir = TempDir::new("sync-refused");
        let mut store = bootstrapped_store(&dir);
        queue(
            &mut store,
            Entity::Account,
            ACCOUNT_ID,
            MutationOp::Create,
            0,
            account_payload(ACCOUNT_ID, "Offline", "2026-12-01T00:00:00.000Z"),
        );
        let state = LocalState::new(store);

        // Port 1 is never served, so the connection is refused locally and no
        // network access is involved.
        let error = state
            .sync("http://127.0.0.1:1", TOKEN)
            .expect_err("a refused transport must fail the sync");
        assert!(
            matches!(error, CommandError::Sync(_)),
            "unexpected error: {error:?}"
        );
        let rendered = error.to_string();
        assert!(
            rendered.contains("sync failed"),
            "unexpected message: {rendered}"
        );
        assert!(
            !rendered.contains(TOKEN),
            "the token must never surface: {rendered}"
        );
        assert!(
            !format!("{error:?}").contains(TOKEN),
            "the token must never surface in Debug output: {error:?}"
        );

        let status = state.status().expect("status");
        assert_eq!(status.pending, 1, "the outbox must stay untouched");
        assert_eq!(status.last_seq, 0, "the cursor must stay untouched");
    }

    /// A store with one account pulled at version 1.
    fn seeded_accounts_store(dir: &TempDir) -> LocalStore {
        let mut store = LocalStore::open(dir.db()).expect("open");
        store
            .apply_batch(
                &[account_change(
                    1,
                    ACCOUNT_ID,
                    "Everyday",
                    "2026-12-01T00:00:00.000Z",
                )],
                1,
            )
            .expect("the seeded row must apply");
        store
    }

    /// Reopens the same database to inspect what a command committed.
    ///
    /// The managed state keeps its own connection; every command commits before
    /// it returns, and WAL lets this second connection read the result.
    fn inspect(dir: &TempDir) -> LocalStore {
        LocalStore::open(dir.db()).expect("the database must reopen for inspection")
    }

    fn pending_account(store: &LocalStore, entity_id: &str) -> PendingMutation {
        store
            .pending_for_entity(Entity::Account, entity_id)
            .expect("the outbox lookup must run")
            .expect("the write must leave a pending mutation")
    }

    #[test]
    fn create_writes_the_mirror_and_queues_the_api_payload() {
        let dir = TempDir::new("write-create");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let result = state
            .create(
                "account",
                json!({
                    "name": "Everyday",
                    "type": "checking",
                    "currency": "EUR",
                    "opening_balance_minor": 500,
                }),
            )
            .expect("a valid create must write");

        assert_eq!(result.version, 1, "a create starts at version 1");
        assert_eq!(
            uuid::Uuid::parse_str(&result.entity_id)
                .expect("the generated id must be a UUID")
                .get_version_num(),
            7,
            "creates generate a UUIDv7 id"
        );

        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, &result.entity_id)
            .expect("the mirror read must run")
            .expect("the create must insert the row");
        assert_eq!(row["id"], json!(result.entity_id));
        assert_eq!(row["name"], json!("Everyday"));
        assert_eq!(row["type"], json!("checking"));
        assert_eq!(row["opening_balance_minor"], json!(500));
        assert_eq!(row["version"], json!(1));
        assert_eq!(row["deleted_at"], Value::Null);
        assert!(
            row["created_at"]
                .as_str()
                .is_some_and(|stamp| !stamp.is_empty()),
            "the shell stamps the row so the list order stays stable: {row:?}"
        );

        let pending = pending_account(&store, &result.entity_id);
        assert_eq!(pending.mutation_id, result.mutation_id);
        assert_eq!(pending.op, MutationOp::Create);
        assert_eq!(pending.base_version, 0);
        assert_eq!(
            pending.payload,
            json!({
                "name": "Everyday",
                "type": "checking",
                "currency": "EUR",
                "opening_balance_minor": 500,
            }),
            "the outbox carries the API payload, without the mirror-managed keys"
        );
        assert_eq!(state.status().expect("status").pending, 1);
    }

    #[test]
    fn create_uses_the_id_in_the_payload_and_canonicalizes_it() {
        let dir = TempDir::new("write-create-id");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let result = state
            .create(
                "account",
                json!({
                    "id": ACCOUNT_ID.to_uppercase(),
                    "name": "Everyday",
                    "type": "checking",
                    "currency": "EUR",
                }),
            )
            .expect("a payload with an id must keep it");

        assert_eq!(result.entity_id, ACCOUNT_ID);
        let store = inspect(&dir);
        assert!(
            store
                .entity_json(Entity::Account, ACCOUNT_ID)
                .expect("read")
                .is_some(),
            "the mirror row is keyed by the canonical id"
        );
    }

    #[test]
    fn an_invalid_id_in_the_create_payload_is_a_typed_error() {
        let dir = TempDir::new("write-create-bad-id");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let error = state
            .create(
                "account",
                json!({
                    "id": "not-a-uuid",
                    "name": "Everyday",
                    "type": "checking",
                    "currency": "EUR",
                }),
            )
            .expect_err("a malformed id must be rejected");
        assert!(
            matches!(error, CommandError::InvalidPayload(_)),
            "unexpected error: {error:?}"
        );

        let store = inspect(&dir);
        assert_eq!(store.count_active(Entity::Account).expect("count"), 0);
        assert_eq!(store.pending_count().expect("pending"), 0);
    }

    #[test]
    fn update_advances_the_row_and_queues_the_patch() {
        let dir = TempDir::new("write-update");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let result = state
            .update("account", ACCOUNT_ID, json!({ "name": "Main" }))
            .expect("a valid update must write");
        assert_eq!(result.entity_id, ACCOUNT_ID);
        assert_eq!(result.version, 2);

        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the update must keep the row");
        assert_eq!(row["name"], json!("Main"));
        assert_eq!(
            row["type"],
            json!("checking"),
            "the fields the patch omits keep their row value"
        );
        assert_eq!(row["version"], json!(2));
        assert_ne!(
            row["updated_at"],
            json!("2026-12-01T00:00:00.000Z"),
            "an edit restamps the row"
        );

        let pending = pending_account(&store, ACCOUNT_ID);
        assert_eq!(pending.mutation_id, result.mutation_id);
        assert_eq!(pending.op, MutationOp::Update);
        assert_eq!(
            pending.base_version, 1,
            "the update is based on the row version"
        );
        assert_eq!(pending.payload, json!({ "name": "Main" }));
    }

    #[test]
    fn two_updates_coalesce_into_one_mutation_with_the_first_id() {
        let dir = TempDir::new("write-coalesce");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let first = state
            .update("account", ACCOUNT_ID, json!({ "name": "Main" }))
            .expect("the first update must write");
        let second = state
            .update("account", ACCOUNT_ID, json!({ "institution": "Bank" }))
            .expect("the second update must write");

        assert_eq!(
            second.mutation_id, first.mutation_id,
            "the second edit reuses the pending mutation id"
        );
        assert_eq!(
            second.version, 2,
            "a second edit stays at the version the pending mutation will produce"
        );

        let store = inspect(&dir);
        assert_eq!(store.pending_count().expect("pending"), 1);
        let pending = pending_account(&store, ACCOUNT_ID);
        assert_eq!(pending.mutation_id, first.mutation_id);
        assert_eq!(pending.op, MutationOp::Update);
        assert_eq!(
            pending.base_version, 1,
            "the pending edit keeps the original base version"
        );
        assert_eq!(
            pending.payload,
            json!({ "name": "Main", "institution": "Bank" })
        );

        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the row must exist");
        assert_eq!(row["name"], json!("Main"));
        assert_eq!(row["institution"], json!("Bank"));
        assert_eq!(row["version"], json!(2));

        // The coalesced update reaches the server at version 2. Once applied,
        // the next edit must queue base_version 2, not a speculative 3.
        let mut store = inspect(&dir);
        store
            .apply_push_result(
                &[AppliedPush {
                    mutation_id: first.mutation_id.clone(),
                    entity_id: ACCOUNT_ID.to_string(),
                    version: 2,
                }],
                &[],
            )
            .expect("the applied update must land");
        let third = state
            .update("account", ACCOUNT_ID, json!({ "notes": "after sync" }))
            .expect("the next edit must write");
        assert_eq!(third.version, 3);
        let store = inspect(&dir);
        let pending = pending_account(&store, ACCOUNT_ID);
        assert_eq!(
            pending.base_version, 2,
            "the next edit bases itself on the applied server version"
        );
    }

    #[test]
    fn an_update_over_a_pending_create_keeps_one_create_mutation() {
        let dir = TempDir::new("write-create-update");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let created = state
            .create(
                "account",
                json!({ "name": "Draft", "type": "checking", "currency": "EUR" }),
            )
            .expect("create");
        let updated = state
            .update("account", &created.entity_id, json!({ "name": "Everyday" }))
            .expect("update");

        assert_eq!(
            updated.mutation_id, created.mutation_id,
            "the edit merges into the pending create"
        );
        assert_eq!(
            updated.version, 1,
            "the coalesced create stays at the version the server assigns"
        );

        let store = inspect(&dir);
        assert_eq!(store.pending_count().expect("pending"), 1);
        let pending = pending_account(&store, &created.entity_id);
        assert_eq!(pending.op, MutationOp::Create);
        assert_eq!(pending.base_version, 0);
        assert_eq!(
            pending.payload,
            json!({ "name": "Everyday", "type": "checking", "currency": "EUR" }),
            "the queued create carries the edited values"
        );

        let row = store
            .entity_json(Entity::Account, &created.entity_id)
            .expect("read")
            .expect("the row must exist");
        assert_eq!(row["name"], json!("Everyday"));
        assert_eq!(row["version"], json!(1));
    }

    #[test]
    fn delete_writes_a_tombstone_and_queues_the_row_json() {
        let dir = TempDir::new("write-delete");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let result = state
            .delete("account", ACCOUNT_ID)
            .expect("a valid delete must write");
        assert_eq!(result.entity_id, ACCOUNT_ID);
        assert_eq!(result.version, 2);

        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("a tombstone stays on disk");
        assert!(
            row["deleted_at"]
                .as_str()
                .is_some_and(|stamp| !stamp.is_empty()),
            "the delete must stamp deleted_at: {row:?}"
        );
        assert_eq!(row["version"], json!(2));

        let pending = pending_account(&store, ACCOUNT_ID);
        assert_eq!(pending.mutation_id, result.mutation_id);
        assert_eq!(pending.op, MutationOp::Delete);
        assert_eq!(pending.base_version, 1);
        assert_eq!(
            pending.payload, row,
            "the delete payload is the tombstoned row"
        );
        assert!(
            state.list("account").expect("list").is_empty(),
            "tombstones stay out of the list"
        );
    }

    #[test]
    fn delete_after_a_pending_create_cancels_the_entry() {
        let dir = TempDir::new("write-delete-draft");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        let created = state
            .create(
                "account",
                json!({ "name": "Draft", "type": "checking", "currency": "EUR" }),
            )
            .expect("create");

        let deleted = state.delete("account", &created.entity_id).expect("delete");
        assert_eq!(
            deleted.mutation_id, created.mutation_id,
            "the cancelled entry keeps its mutation id"
        );
        assert_eq!(deleted.version, 1);

        let store = inspect(&dir);
        assert_eq!(
            store.pending_count().expect("pending"),
            0,
            "the server never saw the create, so nothing is pushed"
        );
        let row = store
            .entity_json(Entity::Account, &created.entity_id)
            .expect("read")
            .expect("the draft stays on disk as a tombstone");
        assert!(row["deleted_at"].as_str().is_some());
        assert_eq!(row["version"], json!(1));

        assert_eq!(
            state.delete("account", &created.entity_id),
            Err(CommandError::MissingRow {
                entity: "account".to_string(),
                entity_id: created.entity_id.clone(),
            }),
            "a tombstoned row is not active"
        );
    }

    #[test]
    fn update_and_delete_require_an_active_row() {
        let dir = TempDir::new("write-missing");
        let mut store = LocalStore::open(dir.db()).expect("open");
        let mut gone = account_payload(GONE_ACCOUNT_ID, "Gone", "2026-12-01T00:00:00.000Z");
        gone["deleted_at"] = json!("2026-12-12T00:00:00.000Z");
        store
            .apply_batch(
                &[RemoteChange {
                    seq: 1,
                    entity: Entity::Account,
                    entity_id: GONE_ACCOUNT_ID.to_string(),
                    op: MutationOp::Delete,
                    version: 2,
                    payload: gone,
                }],
                1,
            )
            .expect("seed the tombstone");
        let state = LocalState::new(store);

        let unknown = uuid::Uuid::now_v7().to_string();
        for entity_id in [unknown.as_str(), GONE_ACCOUNT_ID] {
            let expected = CommandError::MissingRow {
                entity: "account".to_string(),
                entity_id: entity_id.to_string(),
            };
            assert_eq!(
                state.update("account", entity_id, json!({ "name": "X" })),
                Err(expected.clone())
            );
            assert_eq!(state.delete("account", entity_id), Err(expected));
        }
        assert_eq!(
            state.status().expect("status").pending,
            0,
            "a rejected write must not queue"
        );
    }

    #[test]
    fn an_invalid_create_payload_leaves_the_mirror_and_outbox_untouched() {
        let dir = TempDir::new("write-invalid-create");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let missing = state
            .create("account", json!({ "name": "No type" }))
            .expect_err("a payload without the required fields must be rejected");
        assert!(
            matches!(missing, CommandError::InvalidPayload(_)),
            "unexpected error: {missing:?}"
        );
        assert!(
            missing.to_string().contains("invalid"),
            "unexpected message: {missing}"
        );

        let not_object = state
            .create("account", json!(["name"]))
            .expect_err("a payload that is not an object must be rejected");
        assert!(
            matches!(not_object, CommandError::InvalidPayload(_)),
            "unexpected error: {not_object:?}"
        );

        let store = inspect(&dir);
        assert_eq!(store.count_active(Entity::Account).expect("count"), 0);
        assert_eq!(store.pending_count().expect("pending"), 0);
    }

    #[test]
    fn an_invalid_update_payload_leaves_the_mirror_and_outbox_untouched() {
        let dir = TempDir::new("write-invalid-update");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let wrong_type = state
            .update(
                "account",
                ACCOUNT_ID,
                json!({ "opening_balance_minor": "lots" }),
            )
            .expect_err("a field of the wrong type must be rejected");
        assert!(
            matches!(wrong_type, CommandError::InvalidPayload(_)),
            "unexpected error: {wrong_type:?}"
        );

        let tombstone = state
            .update(
                "account",
                ACCOUNT_ID,
                json!({ "deleted_at": "2026-12-12T00:00:00.000Z" }),
            )
            .expect_err("an update must not tombstone the row");
        assert!(
            matches!(tombstone, CommandError::InvalidPayload(_)),
            "unexpected error: {tombstone:?}"
        );

        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the row must survive");
        assert_eq!(row["name"], json!("Everyday"));
        assert_eq!(row["version"], json!(1));
        assert_eq!(row["deleted_at"], Value::Null);
        assert_eq!(store.pending_count().expect("pending"), 0);
    }

    #[test]
    fn writes_reject_an_unknown_entity() {
        let dir = TempDir::new("write-entity");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let unknown = CommandError::UnknownEntity("invoice".to_string());
        assert_eq!(state.create("invoice", json!({})), Err(unknown.clone()));
        assert_eq!(
            state.update("invoice", ACCOUNT_ID, json!({})),
            Err(unknown.clone())
        );
        assert_eq!(state.delete("invoice", ACCOUNT_ID), Err(unknown));
    }

    #[test]
    fn creating_an_id_that_already_exists_is_rejected() {
        let dir = TempDir::new("write-existing");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let error = state
            .create(
                "account",
                json!({
                    "id": ACCOUNT_ID,
                    "name": "Clash",
                    "type": "checking",
                    "currency": "EUR",
                }),
            )
            .expect_err("a create never overwrites an existing row");
        assert!(
            error.to_string().contains("already exists"),
            "unexpected message: {error}"
        );

        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the pulled row must survive");
        assert_eq!(row["name"], json!("Everyday"), "the mirror is untouched");
        assert_eq!(row["version"], json!(1));
        assert_eq!(store.pending_count().expect("pending"), 0);
    }

    #[test]
    fn the_write_result_serializes_with_camel_case_keys() {
        let dir = TempDir::new("write-json");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let result = state
            .create(
                "account",
                json!({ "name": "Everyday", "type": "checking", "currency": "EUR" }),
            )
            .expect("create");
        assert_eq!(
            serde_json::to_value(&result).expect("serialize"),
            json!({
                "entityId": result.entity_id,
                "mutationId": result.mutation_id,
                "version": 1,
            }),
            "the webview contract is camelCase"
        );
    }

    #[test]
    fn the_queued_payload_matches_the_mirror_row() {
        let dir = TempDir::new("write-payload");
        let state = LocalState::new(seeded_accounts_store(&dir));

        state
            .update(
                "account",
                ACCOUNT_ID,
                json!({ "name": "Main", "institution": "Bank" }),
            )
            .expect("update");
        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the row must exist");
        let pending = pending_account(&store, ACCOUNT_ID);
        let payload = pending
            .payload
            .as_object()
            .expect("the queued payload must be an object");
        assert!(!payload.is_empty());
        for (key, value) in payload {
            assert_eq!(
                row.get(key.as_str()),
                Some(value),
                "the queued {key} must match the mirror row"
            );
        }

        state.delete("account", ACCOUNT_ID).expect("delete");
        let store = inspect(&dir);
        let row = store
            .entity_json(Entity::Account, ACCOUNT_ID)
            .expect("read")
            .expect("the tombstone must exist");
        assert_eq!(
            pending_account(&store, ACCOUNT_ID).payload,
            row,
            "the delete queues the tombstoned row itself"
        );
    }

    #[test]
    fn get_reads_one_mirror_row_as_json() {
        let dir = TempDir::new("get");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let row = state
            .get("account", ACCOUNT_ID)
            .expect("the read must run")
            .expect("the pulled row must be readable");
        assert_eq!(row["id"], json!(ACCOUNT_ID));
        assert_eq!(row["name"], json!("Everyday"));
        assert_eq!(row["type"], json!("checking"));
        assert_eq!(row["opening_balance_minor"], json!(1_000));
        assert_eq!(row["version"], json!(1));
        assert_eq!(row["deleted_at"], Value::Null);
        assert_eq!(
            serde_json::to_value(&row).expect("serialize"),
            row,
            "the row is already a JSON document"
        );

        // A write through the command layer is readable immediately, which is
        // what the web view does to return the row an offline write produced.
        let created = state
            .create(
                "account",
                json!({ "name": "Draft", "type": "checking", "currency": "EUR" }),
            )
            .expect("create");
        let written = state
            .get("account", &created.entity_id)
            .expect("the read must run")
            .expect("the created row must be readable");
        assert_eq!(written["name"], json!("Draft"));
        assert_eq!(written["version"], json!(1));

        // The mirror keeps tombstones, and this read reports the row as stored.
        state.delete("account", ACCOUNT_ID).expect("delete");
        let tombstone = state
            .get("account", ACCOUNT_ID)
            .expect("the read must run")
            .expect("a tombstone stays readable");
        assert!(
            tombstone["deleted_at"]
                .as_str()
                .is_some_and(|stamp| !stamp.is_empty()),
            "the read must return the tombstoned row: {tombstone:?}"
        );
        assert!(state.list("account").expect("list").len() == 1);
    }

    #[test]
    fn an_account_archive_lands_as_archived_at() {
        let dir = TempDir::new("write-archive");
        let state = LocalState::new(seeded_accounts_store(&dir));

        // The web layer sends the API's archived flag as the mirror column.
        let archived = state
            .update(
                "account",
                ACCOUNT_ID,
                json!({ "archived_at": "2026-12-14T09:30:00.000Z" }),
            )
            .expect("the archive must write");
        assert_eq!(archived.version, 2);
        let row = state
            .get("account", ACCOUNT_ID)
            .expect("read")
            .expect("the row must exist");
        assert_eq!(row["archived_at"], json!("2026-12-14T09:30:00.000Z"));
        assert_eq!(
            row["name"],
            json!("Everyday"),
            "an archive keeps the other fields"
        );

        state
            .update("account", ACCOUNT_ID, json!({ "archived_at": null }))
            .expect("the restore must write");
        let row = state
            .get("account", ACCOUNT_ID)
            .expect("read")
            .expect("the row must exist");
        assert_eq!(row["archived_at"], Value::Null);
    }

    #[test]
    fn get_rejects_an_unknown_entity() {
        let dir = TempDir::new("get-entity");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let error = state
            .get("invoice", ACCOUNT_ID)
            .expect_err("an unknown entity must be rejected");
        assert_eq!(error, CommandError::UnknownEntity("invoice".to_string()));
        assert!(
            error.to_string().contains("unsupported entity"),
            "unexpected message: {error}"
        );
    }

    #[test]
    fn get_answers_null_for_a_missing_id() {
        let dir = TempDir::new("get-missing");
        let state = LocalState::new(seeded_accounts_store(&dir));

        let unknown = uuid::Uuid::now_v7().to_string();
        assert_eq!(state.get("account", &unknown), Ok(None));
        assert_eq!(state.get("category", ACCOUNT_ID), Ok(None));
        assert_eq!(
            state.get("account", "not-a-uuid"),
            Ok(None),
            "an id the mirror never stored is simply absent"
        );
    }
}
