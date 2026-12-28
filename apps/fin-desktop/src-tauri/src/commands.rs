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
    chat_with_provider, probe_provider, AiChatError, AiChatRequest, AiChatResponse,
    AiHttpClient, AiSecretError, AiSecretStore, BackupCounts, BootstrapSnapshot, Conflict,
    ConnectHttpClient, CredentialError, CredentialStore, Entity, KeyringAiSecretStore,
    KeyringCredentialStore, LocalStore, LocalWrite, LocalWriteRequest, LoginResponse,
    LoginTokens, LoginUser, MutationOp, Profile, ReqwestAiHttpClient, StoreError,
    StoredServerCredentials, SyncApi, SyncError, SyncHttpClient, SyncRunner, SyncSummary,
    DEFAULT_BASE_CURRENCY, LIST_LIMIT, NOT_LOCAL_PROFILE_MESSAGE, CREDENTIALS_NOT_SAVED_NOTICE,
    WRONG_PASSPHRASE_MESSAGE,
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

/// The `local_profile` response: the device profile the webview reads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ProfileView {
    /// `local` for a device-only ledger, `server` for a connected account.
    pub mode: String,
    /// Stable identity of the ledger on this device.
    pub profile_id: String,
    pub base_currency: String,
    pub created_at: String,
}

impl From<Profile> for ProfileView {
    fn from(profile: Profile) -> Self {
        Self {
            mode: profile.mode.as_str().to_string(),
            profile_id: profile.profile_id,
            base_currency: profile.base_currency,
            created_at: profile.created_at,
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

/// The entity counts a backup document holds.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize)]
pub struct BackupCountsView {
    pub accounts: usize,
    pub categories: usize,
    pub transactions: usize,
    pub subscriptions: usize,
    pub budgets: usize,
    pub goals: usize,
    pub fx_rates: usize,
}

impl From<BackupCounts> for BackupCountsView {
    fn from(counts: BackupCounts) -> Self {
        Self {
            accounts: counts.accounts,
            categories: counts.categories,
            transactions: counts.transactions,
            subscriptions: counts.subscriptions,
            budgets: counts.budgets,
            goals: counts.goals,
            fx_rates: counts.fx_rates,
        }
    }
}

/// The `local_export_backup` response.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct BackupExportView {
    /// The dated file name the webview saves the document under.
    pub file_name: String,
    /// The `fin-local-backup` document, exactly as it must be written.
    pub document: Value,
}

/// The `local_backup_preview` response: what a restore would write.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct BackupPreviewView {
    pub exported_at: String,
    pub app_version: String,
    /// The base currency the device adopts when it restores the document.
    pub base_currency: String,
    pub counts: BackupCountsView,
    /// True when the file was a v2 encrypted envelope.
    pub encrypted: bool,
}

/// The `local_restore_backup` response.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct RestoreReportView {
    /// The profile after the restore: local mode, same id, new base currency.
    pub profile: ProfileView,
    pub counts: BackupCountsView,
}

/// The `local_login` response: the server login plus whether the OS keyring
/// saved the refresh token for the next restart.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct LoginResultView {
    pub user: LoginUser,
    pub tokens: LoginTokens,
    pub credentials_persisted: bool,
    pub credentials_notice: Option<String>,
}

/// The `local_restore_session` response.
#[derive(Clone, PartialEq, Serialize)]
pub struct RestoredSessionView {
    pub user: LoginUser,
    pub access_token: String,
    pub base_url: String,
    pub credentials_persisted: bool,
    pub credentials_notice: Option<String>,
}

impl fmt::Debug for RestoredSessionView {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("RestoredSessionView")
            .field("user", &self.user)
            .field("access_token", &"<redacted>")
            .field("base_url", &self.base_url)
            .field("credentials_persisted", &self.credentials_persisted)
            .field("credentials_notice", &self.credentials_notice)
            .finish()
    }
}

/// The `local_refresh_session` response.
#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct RefreshedSessionView {
    pub access_token: String,
    pub base_url: String,
    pub credentials_persisted: bool,
    pub credentials_notice: Option<String>,
}

impl fmt::Debug for RefreshedSessionView {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("RefreshedSessionView")
            .field("access_token", &"<redacted>")
            .field("base_url", &self.base_url)
            .field("credentials_persisted", &self.credentials_persisted)
            .field("credentials_notice", &self.credentials_notice)
            .finish()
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
    /// The requested entity is not one of the seven synced entities.
    UnknownEntity(String),
    /// The entity has no active mirror row with that id.
    MissingRow { entity: String, entity_id: String },
    /// The write payload is not a valid document for that entity.
    InvalidPayload(String),
    /// The mutation id names no pending conflict.
    UnknownConflict(String),
    /// The sync request could not be built or did not complete.
    Sync(String),
    /// The connect request could not be built or did not complete.
    Connect(String),
    /// An operation needs a device profile and there is none.
    NoProfile,
    /// The backup document was rejected; the message names the offending path.
    InvalidBackup(String),
    /// AES-GCM rejected the backup passphrase or the ciphertext was tampered with.
    WrongPassphrase,
    /// The device profile is a server profile, so it has no local backup.
    NotLocalProfile,
    /// The OS keyring is unavailable or returned malformed credentials.
    CredentialsUnavailable(String),
    /// The server rejected the stored refresh token; the keyring was cleared.
    SessionExpired,
    /// A local AI provider secret or chat request failed safely.
    Ai(String),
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
            CommandError::Connect(message) => write!(formatter, "connect failed: {message}"),
            CommandError::NoProfile => {
                write!(
                    formatter,
                    "there is no device profile yet; choose how to use Fin first"
                )
            }
            CommandError::InvalidBackup(message) => write!(formatter, "invalid backup: {message}"),
            CommandError::WrongPassphrase => write!(formatter, "{WRONG_PASSPHRASE_MESSAGE}"),
            CommandError::NotLocalProfile => write!(formatter, "{NOT_LOCAL_PROFILE_MESSAGE}"),
            CommandError::CredentialsUnavailable(message) => {
                write!(formatter, "credentials unavailable: {message}")
            }
            CommandError::SessionExpired => {
                write!(formatter, "the server session has expired; sign in again")
            }
            CommandError::Ai(message) => write!(formatter, "{message}"),
        }
    }
}

impl CommandError {
    fn from_ai_secret(error: AiSecretError) -> Self {
        CommandError::Ai(error.to_string())
    }

    fn from_ai_chat(error: AiChatError) -> Self {
        CommandError::Ai(error.to_string())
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
            StoreError::NoProfile => CommandError::NoProfile,
            StoreError::InvalidBackup(message) => CommandError::InvalidBackup(message),
            StoreError::WrongPassphrase => CommandError::WrongPassphrase,
            StoreError::NotLocalProfile => CommandError::NotLocalProfile,
            other => CommandError::Store(other.to_string()),
        }
    }
}

impl From<SyncError> for CommandError {
    fn from(error: SyncError) -> Self {
        CommandError::Sync(error.to_string())
    }
}

impl From<CredentialError> for CommandError {
    fn from(error: CredentialError) -> Self {
        CommandError::CredentialsUnavailable(error.to_string())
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
    credentials: Arc<dyn CredentialStore>,
    ai_secrets: Arc<dyn AiSecretStore>,
    ai_http: Arc<dyn AiHttpClient>,
}

impl LocalState {
    /// Wraps a store the shell opened with the runtime OS keyring store.
    pub fn new(store: LocalStore) -> Self {
        Self::new_with_credentials(store, Arc::new(KeyringCredentialStore::new()))
    }

    /// Wraps a store with an explicit credential store, for tests and callers
    /// that need a deterministic keyring.
    pub fn new_with_credentials(
        store: LocalStore,
        credentials: Arc<dyn CredentialStore>,
    ) -> Self {
        Self::new_with_ai(
            store,
            credentials,
            Arc::new(KeyringAiSecretStore::new()),
            Arc::new(ReqwestAiHttpClient::new()),
        )
    }

    /// Wraps a store with explicit credential and AI seams, for tests.
    pub fn new_with_ai(
        store: LocalStore,
        credentials: Arc<dyn CredentialStore>,
        ai_secrets: Arc<dyn AiSecretStore>,
        ai_http: Arc<dyn AiHttpClient>,
    ) -> Self {
        Self {
            store: Some(Arc::new(Mutex::new(store))),
            credentials,
            ai_secrets,
            ai_http,
        }
    }

    /// A state whose database never opened.
    pub fn unavailable() -> Self {
        Self {
            store: None,
            credentials: Arc::new(KeyringCredentialStore::new()),
            ai_secrets: Arc::new(KeyringAiSecretStore::new()),
            ai_http: Arc::new(ReqwestAiHttpClient::new()),
        }
    }

    /// Stores one local AI provider key in the OS keyring.
    pub fn save_ai_secret(&self, provider_id: &str, api_key: &str) -> Result<(), CommandError> {
        self.ai_secrets
            .save(provider_id, api_key)
            .map_err(CommandError::from_ai_secret)
    }

    /// Removes one local AI provider key; an absent entry succeeds.
    pub fn delete_ai_secret(&self, provider_id: &str) -> Result<(), CommandError> {
        self.ai_secrets
            .delete(provider_id)
            .map_err(CommandError::from_ai_secret)
    }

    /// Runs one provider chat request with the keyring-held secret.
    pub fn ai_chat(&self, request: &AiChatRequest) -> Result<AiChatResponse, CommandError> {
        chat_with_provider(self.ai_secrets.as_ref(), self.ai_http.as_ref(), request)
            .map_err(CommandError::from_ai_chat)
    }

    /// Proves reachability and key validity with a one-token chat.
    pub fn ai_probe(
        &self,
        provider_id: &str,
        provider: &str,
        model: &str,
        base_url: Option<&str>,
    ) -> Result<String, CommandError> {
        probe_provider(
            self.ai_secrets.as_ref(),
            self.ai_http.as_ref(),
            provider_id,
            provider,
            model,
            base_url,
        )
        .map_err(CommandError::from_ai_chat)
    }

    /// Fails before any network work when the database never opened.
    fn require_store(&self) -> Result<(), CommandError> {
        if self.store.is_some() {
            Ok(())
        } else {
            Err(CommandError::Unavailable)
        }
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
    #[allow(dead_code)] // Used by the command tests; kept for parity with list_page.
    pub fn list(&self, entity: &str) -> Result<Vec<Value>, CommandError> {
        self.list_limited(entity, LIST_LIMIT)
    }

    /// [`Self::list`] with an explicit cap.
    #[allow(dead_code)] // Used by list and the command tests.
    pub fn list_limited(&self, entity: &str, limit: u32) -> Result<Vec<Value>, CommandError> {
        let entity = Entity::from_str(entity)?;
        Ok(self.lock()?.list_active_limited(entity, limit)?)
    }

    /// One page of the active rows of one entity.
    ///
    /// `limit` is a page size, bounded by [`LIST_LIMIT`], and `offset` walks
    /// the pages in `(created_at, id)` order. The web reader keeps paging
    /// until a short page, so a mirror larger than one page is never truncated.
    pub fn list_page(
        &self,
        entity: &str,
        limit: u32,
        offset: u32,
    ) -> Result<Vec<Value>, CommandError> {
        if !(1..=LIST_LIMIT).contains(&limit) {
            return Err(CommandError::InvalidPayload(format!(
                "a page size must be between 1 and {LIST_LIMIT}"
            )));
        }
        let entity = Entity::from_str(entity)?;
        Ok(self.lock()?.list_active_page(entity, offset, limit)?)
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

    /// Reads the device profile; `None` means this is a first run.
    pub fn profile(&self) -> Result<Option<ProfileView>, CommandError> {
        Ok(self.lock()?.profile()?.map(ProfileView::from))
    }

    /// Creates the local profile and seeds the starter ledger once.
    pub fn init_local(&self) -> Result<ProfileView, CommandError> {
        let mut store = self.lock()?;
        Ok(ProfileView::from(
            store.init_local_profile(DEFAULT_BASE_CURRENCY)?,
        ))
    }

    /// Stores a new base currency on the device profile.
    pub fn set_base_currency(&self, currency: &str) -> Result<ProfileView, CommandError> {
        let mut store = self.lock()?;
        Ok(ProfileView::from(store.set_base_currency(currency)?))
    }

    /// Uploads the outbox to an empty server account.
    pub fn upload(&self, base_url: &str, access_token: &str) -> Result<SyncReport, CommandError> {
        self.require_store()?;
        let mut api = SyncHttpClient::new(base_url, access_token)?;
        self.upload_with(&mut api)
    }

    /// [`Self::upload`] against any [`SyncApi`].
    pub fn upload_with<A: SyncApi>(&self, api: &mut A) -> Result<SyncReport, CommandError> {
        let mut store = self.lock()?;
        let summary = SyncRunner::new(api, &mut store).upload()?;
        Ok(SyncReport::from(summary))
    }

    /// Reports whether the server account has no financial data.
    pub fn server_empty(&self, base_url: &str, access_token: &str) -> Result<bool, CommandError> {
        self.require_store()?;
        let mut api = SyncHttpClient::new(base_url, access_token)?;
        self.server_empty_with(&mut api)
    }

    /// [`Self::server_empty`] against any [`SyncApi`].
    pub fn server_empty_with<A: SyncApi>(&self, api: &mut A) -> Result<bool, CommandError> {
        let response = api.bootstrap()?;
        Ok(fin_desktop_local::snapshot_is_empty(&response))
    }

    /// Replaces the local ledger with the server snapshot and flips the profile.
    pub fn use_server(
        &self,
        base_url: &str,
        access_token: &str,
    ) -> Result<ProfileView, CommandError> {
        self.require_store()?;
        let mut api = SyncHttpClient::new(base_url, access_token)?;
        self.use_server_with(&mut api)
    }

    /// [`Self::use_server`] against any [`SyncApi`].
    pub fn use_server_with<A: SyncApi>(&self, api: &mut A) -> Result<ProfileView, CommandError> {
        let snapshot: BootstrapSnapshot = api.bootstrap()?.into();
        let mut store = self.lock()?;
        Ok(ProfileView::from(store.adopt_server_snapshot(&snapshot)?))
    }

    /// Exports the local ledger as a plaintext `fin-local-backup` document.
    ///
    /// A server profile is refused: it keeps the server export.
    #[allow(dead_code)] // Used by the command tests; the command passes an optional passphrase.
    pub fn export_backup(&self) -> Result<BackupExportView, CommandError> {
        self.export_backup_with_passphrase(None)
    }

    /// Exports the local ledger, encrypting it when a passphrase is present.
    pub fn export_backup_with_passphrase(
        &self,
        passphrase: Option<&str>,
    ) -> Result<BackupExportView, CommandError> {
        let export = self
            .lock()?
            .export_backup_with_passphrase(env!("CARGO_PKG_VERSION"), passphrase)?;
        Ok(BackupExportView {
            file_name: export.file_name,
            document: export.document,
        })
    }

    /// Validates a backup document and reports what a restore would write.
    ///
    /// The preview never writes: it is what the destructive confirmation shows
    /// before `local_restore_backup` runs.
    #[allow(dead_code)] // Used by the command tests; the command passes an optional passphrase.
    pub fn preview_backup(&self, contents: &str) -> Result<BackupPreviewView, CommandError> {
        self.preview_backup_with_passphrase(contents, None)
    }

    /// Validates a plaintext or encrypted backup without touching the ledger.
    pub fn preview_backup_with_passphrase(
        &self,
        contents: &str,
        passphrase: Option<&str>,
    ) -> Result<BackupPreviewView, CommandError> {
        let preview = self
            .lock()?
            .preview_backup_with_passphrase(contents, passphrase)?;
        Ok(BackupPreviewView {
            exported_at: preview.exported_at,
            app_version: preview.app_version,
            base_currency: preview.base_currency,
            counts: preview.counts.into(),
            encrypted: preview.encrypted,
        })
    }

    /// Replaces the local ledger with a validated plaintext backup document.
    #[allow(dead_code)] // Used by the command tests; the command passes an optional passphrase.
    pub fn restore_backup(&self, contents: &str) -> Result<RestoreReportView, CommandError> {
        self.restore_backup_with_passphrase(contents, None)
    }

    /// Replaces the local ledger with a validated plaintext or encrypted backup.
    pub fn restore_backup_with_passphrase(
        &self,
        contents: &str,
        passphrase: Option<&str>,
    ) -> Result<RestoreReportView, CommandError> {
        let report = self
            .lock()?
            .restore_backup_with_passphrase(contents, passphrase)?;
        Ok(RestoreReportView {
            profile: ProfileView::from(report.profile),
            counts: report.counts.into(),
        })
    }

    /// Persists the refresh token, base URL and email in the configured store.
    #[allow(dead_code)] // Used by the command tests and the credential-store path.
    pub fn save_server_credentials(
        &self,
        base_url: &str,
        email: &str,
        refresh_token: &str,
    ) -> Result<(), CommandError> {
        self.credentials
            .save(&StoredServerCredentials::new(
                base_url,
                email,
                refresh_token,
            ))
            .map_err(CommandError::from)
    }

    /// Removes any persisted server credentials.
    pub fn clear_credentials(&self) -> Result<(), CommandError> {
        self.credentials.clear().map_err(CommandError::from)
    }

    fn clear_credentials_best_effort(&self) {
        let _ = self.credentials.clear();
    }

    fn persist_credentials(
        &self,
        credentials: &StoredServerCredentials,
    ) -> (bool, Option<String>) {
        match self.credentials.save(credentials) {
            Ok(()) => (true, None),
            Err(_) => (false, Some(CREDENTIALS_NOT_SAVED_NOTICE.to_string())),
        }
    }

    /// Logs in and persists the refresh token, base URL and email when the OS
    /// keyring is available.
    ///
    /// An unavailable keyring never fails the login: the response carries the
    /// memory-only notice instead, and no plaintext fallback is ever written.
    pub fn login(
        &self,
        base_url: &str,
        email: &str,
        password: &str,
    ) -> Result<LoginResultView, CommandError> {
        let client = ConnectHttpClient::new(base_url)
            .map_err(|error| CommandError::Connect(error.to_string()))?;
        let response = client
            .login(email, password)
            .map_err(|error| CommandError::Connect(error.to_string()))?;
        let stored = StoredServerCredentials::new(
            client.base_url(),
            response.user.email.clone(),
            response.tokens.refresh_token.clone(),
        );
        let (credentials_persisted, credentials_notice) = self.persist_credentials(&stored);
        Ok(LoginResultView {
            user: response.user,
            tokens: response.tokens,
            credentials_persisted,
            credentials_notice,
        })
    }

    /// Refreshes the native server session from the stored refresh token.
    ///
    /// The rotated refresh token overwrites the keyring before the access
    /// token is returned. A 401 clears the keyring and answers the typed
    /// session-expired error; a transport failure keeps the stored token.
    /// Returns `Ok(None)` when no native session is stored, so a browser-cookie
    /// session inside the desktop shell can still refresh through its cookie.
    pub fn refresh_session(&self) -> Result<Option<RefreshedSessionView>, CommandError> {
        let Some(stored) = self.credentials.load().map_err(CommandError::from)? else {
            return Ok(None);
        };
        let client = ConnectHttpClient::new(&stored.base_url)
            .map_err(|error| CommandError::Connect(error.to_string()))?;
        let tokens = match client.refresh(&stored.refresh_token) {
            Ok(tokens) => tokens,
            Err(SyncError::Status { status: 401, .. }) => {
                self.clear_credentials_best_effort();
                return Err(CommandError::SessionExpired);
            }
            Err(error) => return Err(CommandError::Connect(error.to_string())),
        };
        let rotated = StoredServerCredentials::new(
            client.base_url(),
            stored.email.clone(),
            tokens.refresh_token.clone(),
        );
        let (credentials_persisted, credentials_notice) = self.persist_credentials(&rotated);
        Ok(Some(RefreshedSessionView {
            access_token: tokens.access_token,
            base_url: client.base_url().to_string(),
            credentials_persisted,
            credentials_notice,
        }))
    }

    /// Restores the native server session on restart from the keyring.
    ///
    /// Returns `Ok(None)` when no credentials are stored or the server
    /// revoked the refresh token (after clearing the keyring). A keyring
    /// failure is the typed [`CommandError::CredentialsUnavailable`].
    pub fn restore_session(&self) -> Result<Option<RestoredSessionView>, CommandError> {
        let Some(stored) = self.credentials.load().map_err(CommandError::from)? else {
            return Ok(None);
        };
        let client = ConnectHttpClient::new(&stored.base_url)
            .map_err(|error| CommandError::Connect(error.to_string()))?;
        let tokens = match client.refresh(&stored.refresh_token) {
            Ok(tokens) => tokens,
            Err(SyncError::Status { status: 401, .. }) => {
                self.clear_credentials_best_effort();
                return Ok(None);
            }
            Err(error) => return Err(CommandError::Connect(error.to_string())),
        };
        // The server revokes the old refresh token as soon as this response is
        // issued, so the rotated token is persisted before any later request.
        let rotated = StoredServerCredentials::new(
            client.base_url(),
            stored.email.clone(),
            tokens.refresh_token.clone(),
        );
        let (credentials_persisted, credentials_notice) = self.persist_credentials(&rotated);
        let user = match client.me(&tokens.access_token) {
            Ok(user) => user,
            Err(SyncError::Status { status: 401, .. }) => {
                self.clear_credentials_best_effort();
                return Ok(None);
            }
            Err(error) => return Err(CommandError::Connect(error.to_string())),
        };
        Ok(Some(RestoredSessionView {
            user,
            access_token: tokens.access_token,
            base_url: client.base_url().to_string(),
            credentials_persisted,
            credentials_notice,
        }))
    }
}

/// Logs in to a server once; the tokens never touch the local store.
#[allow(dead_code)] // Kept as the shared login helper covered directly by tests.
pub fn login_to_server(
    base_url: &str,
    email: &str,
    password: &str,
) -> Result<LoginResponse, CommandError> {
    let client = ConnectHttpClient::new(base_url)
        .map_err(|error| CommandError::Connect(error.to_string()))?;
    client
        .login(email, password)
        .map_err(|error| CommandError::Connect(error.to_string()))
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

/// `local_list`: one page of active rows of one entity as JSON objects.
///
/// `limit` and `offset` default to the first full page, so an older caller
/// that sends only the entity keeps its behavior.
#[tauri::command(async)]
pub fn local_list(
    state: tauri::State<'_, LocalState>,
    entity: String,
    limit: Option<u32>,
    offset: Option<u32>,
) -> Result<Vec<Value>, CommandError> {
    state.list_page(&entity, limit.unwrap_or(LIST_LIMIT), offset.unwrap_or(0))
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

/// `local_profile`: the device profile, or null on a first run.
#[tauri::command(async)]
pub fn local_profile(
    state: tauri::State<'_, LocalState>,
) -> Result<Option<ProfileView>, CommandError> {
    state.profile()
}

/// `local_init`: creates the local profile and seeds the starter ledger once.
#[tauri::command(async)]
pub fn local_init(state: tauri::State<'_, LocalState>) -> Result<ProfileView, CommandError> {
    state.init_local()
}

/// `local_set_base_currency`: stores the base currency the profile reports in.
#[tauri::command(async)]
pub fn local_set_base_currency(
    state: tauri::State<'_, LocalState>,
    currency: String,
) -> Result<ProfileView, CommandError> {
    state.set_base_currency(&currency)
}

/// `local_login`: one login against a server, persisting the refresh token,
/// server URL and email in the OS keyring. The access token stays in memory.
#[tauri::command]
pub async fn local_login(
    state: tauri::State<'_, LocalState>,
    base_url: String,
    email: String,
    password: String,
) -> Result<LoginResultView, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.login(&base_url, &email, &password))
        .await
        .map_err(|error| CommandError::Connect(format!("the login task did not finish: {error}")))?
}

/// `local_restore_session`: restores the native server session from the OS keyring.
#[tauri::command]
pub async fn local_restore_session(
    state: tauri::State<'_, LocalState>,
) -> Result<Option<RestoredSessionView>, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.restore_session())
        .await
        .map_err(|error| CommandError::Connect(format!("the restore task did not finish: {error}")))?
}

/// `local_refresh_session`: refreshes the native server session and rotates
/// the refresh token in the OS keyring.
#[tauri::command]
pub async fn local_refresh_session(
    state: tauri::State<'_, LocalState>,
) -> Result<Option<RefreshedSessionView>, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.refresh_session())
        .await
        .map_err(|error| CommandError::Connect(format!("the refresh task did not finish: {error}")))?
}

/// `local_clear_credentials`: clears the keyring-held server session.
#[tauri::command(async)]
pub fn local_clear_credentials(state: tauri::State<'_, LocalState>) -> Result<(), CommandError> {
    state.clear_credentials()
}

/// `local_server_empty`: true when the server account holds no data at all.
#[tauri::command]
pub async fn local_server_empty(
    state: tauri::State<'_, LocalState>,
    base_url: String,
    access_token: String,
) -> Result<bool, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.server_empty(&base_url, &access_token))
        .await
        .map_err(|error| CommandError::Sync(format!("the check task did not finish: {error}")))?
}

/// `local_upload`: pushes the outbox, then bootstraps and pulls.
#[tauri::command]
pub async fn local_upload(
    state: tauri::State<'_, LocalState>,
    base_url: String,
    access_token: String,
) -> Result<SyncReport, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.upload(&base_url, &access_token))
        .await
        .map_err(|error| CommandError::Sync(format!("the upload task did not finish: {error}")))?
}

/// `local_use_server`: replaces the local ledger with the server snapshot.
#[tauri::command]
pub async fn local_use_server(
    state: tauri::State<'_, LocalState>,
    base_url: String,
    access_token: String,
) -> Result<ProfileView, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.use_server(&base_url, &access_token))
        .await
        .map_err(|error| CommandError::Sync(format!("the adopt task did not finish: {error}")))?
}

/// `local_export_backup`: the local ledger as a plaintext or encrypted backup.
#[tauri::command(async)]
pub fn local_export_backup(
    state: tauri::State<'_, LocalState>,
    passphrase: Option<String>,
) -> Result<BackupExportView, CommandError> {
    state.export_backup_with_passphrase(passphrase.as_deref())
}

/// `local_backup_preview`: validates a backup and reports the entity counts.
#[tauri::command(async)]
pub fn local_backup_preview(
    state: tauri::State<'_, LocalState>,
    contents: String,
    passphrase: Option<String>,
) -> Result<BackupPreviewView, CommandError> {
    state.preview_backup_with_passphrase(&contents, passphrase.as_deref())
}

/// `local_restore_backup`: atomically replaces the ledger with a backup.
#[tauri::command(async)]
pub fn local_restore_backup(
    state: tauri::State<'_, LocalState>,
    contents: String,
    passphrase: Option<String>,
) -> Result<RestoreReportView, CommandError> {
    state.restore_backup_with_passphrase(&contents, passphrase.as_deref())
}

/// `local_ai_save_secret`: stores one AI provider API key in the OS keyring.
#[tauri::command(async)]
pub fn local_ai_save_secret(
    state: tauri::State<'_, LocalState>,
    provider_id: String,
    api_key: String,
) -> Result<(), CommandError> {
    state.save_ai_secret(&provider_id, &api_key)
}

/// `local_ai_delete_secret`: removes one AI provider API key from the keyring.
#[tauri::command(async)]
pub fn local_ai_delete_secret(
    state: tauri::State<'_, LocalState>,
    provider_id: String,
) -> Result<(), CommandError> {
    state.delete_ai_secret(&provider_id)
}

/// `local_ai_chat`: one provider chat request, run off the UI thread.
#[tauri::command]
pub async fn local_ai_chat(
    state: tauri::State<'_, LocalState>,
    request: AiChatRequest,
) -> Result<AiChatResponse, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || state.ai_chat(&request))
        .await
        .map_err(|error| CommandError::Ai(format!("the AI task did not finish: {error}")))?
}

/// `local_ai_probe`: minimal chat proving provider reachability and key validity.
#[tauri::command]
pub async fn local_ai_probe(
    state: tauri::State<'_, LocalState>,
    provider_id: String,
    provider: String,
    model: String,
    base_url: Option<String>,
) -> Result<String, CommandError> {
    let state = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || {
        state.ai_probe(&provider_id, &provider, &model, base_url.as_deref())
    })
    .await
    .map_err(|error| CommandError::Ai(format!("the AI probe task did not finish: {error}")))?
}

#[cfg(test)]
mod tests {
    use std::collections::VecDeque;
    use std::fs;
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::sync::Once;
    use std::thread::{self, JoinHandle};
    use std::time::{Duration, Instant};

    use fin_desktop_local::{
        AppliedMutation, AppliedPush, BootstrapResponse, BootstrapSnapshot, ConflictEntry,
        EnqueueOutcome, MemoryCredentialStore, MutationOp, NewMutation, PendingMutation,
        PullResponse, PushConflict, PushRequest, PushResponse, RemoteChange, SyncApi, SyncError,
    };
    use serde_json::json;

    use super::*;

    const ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000001";
    const OTHER_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000002";
    const TIE_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000009";
    const GONE_ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000010";
    const CATEGORY_ID: &str = "0194f0a0-0000-7000-8000-000000000003";
    const GOAL_ID: &str = "0194f0a0-0000-7000-8000-000000000011";
    const TOKEN: &str = "s3cr3t-access-token-0123456789";

    static NEXT: AtomicU64 = AtomicU64::new(0);

    fn ensure_test_database_key() {
        static INIT: Once = Once::new();
        INIT.call_once(|| {
            std::env::set_var(
                fin_desktop_local::DB_KEY_ENV,
                "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
            );
        });
    }

    /// A temporary directory that removes itself, and its WAL files, on drop.
    struct TempDir {
        path: PathBuf,
    }

    impl TempDir {
        fn new(label: &str) -> Self {
            ensure_test_database_key();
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

    // --- profile, upload and server connection ---------------------------

    #[test]
    fn profile_commands_create_a_local_profile_and_seed_it_once() {
        let dir = TempDir::new("profile-command");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        assert_eq!(state.profile().expect("profile"), None);

        let created = state
            .init_local()
            .expect("the local profile must initialize");
        assert_eq!(created.mode, "local");
        assert_eq!(created.base_currency, "EUR");
        assert!(!created.profile_id.is_empty());
        assert_eq!(
            serde_json::to_value(&created).expect("serialize"),
            json!({
                "mode": "local",
                "profile_id": created.profile_id,
                "base_currency": "EUR",
                "created_at": created.created_at,
            }),
            "the webview contract is the snake_case profile fields"
        );
        assert_eq!(state.profile().expect("profile"), Some(created.clone()));

        let store = inspect(&dir);
        assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
        assert_eq!(store.count_active(Entity::Category).expect("categories"), 7);
        assert_eq!(store.pending_count().expect("pending"), 8);

        assert_eq!(
            state.init_local().expect("a second init"),
            created,
            "a second init is a no-op"
        );
        let store = inspect(&dir);
        assert_eq!(store.pending_count().expect("pending"), 8);

        let updated = state
            .set_base_currency("usd")
            .expect("the base currency updates");
        assert_eq!(updated.base_currency, "USD");
        assert_eq!(updated.profile_id, created.profile_id);

        let error = state
            .set_base_currency("dollars-1")
            .expect_err("a currency with a symbol must be rejected");
        assert!(
            matches!(error, CommandError::InvalidPayload(_)),
            "unexpected error: {error:?}"
        );
    }

    #[test]
    fn an_existing_session_install_reads_as_a_server_profile() {
        let dir = TempDir::new("profile-server-command");
        let mut store = LocalStore::open(dir.db()).expect("open");
        store
            .replace_from_bootstrap(&BootstrapSnapshot {
                last_seq: 3,
                ..BootstrapSnapshot::default()
            })
            .expect("bootstrap");
        let state = LocalState::new(store);

        let profile = state
            .profile()
            .expect("profile")
            .expect("a bootstrapped install has a profile");
        assert_eq!(profile.mode, "server");
        assert_eq!(profile.base_currency, "EUR");
        assert_eq!(
            state.profile().expect("profile").expect("profile"),
            profile,
            "the server profile identity is stable"
        );
    }

    #[test]
    fn upload_pushes_the_outbox_before_bootstrapping_and_flips_nothing() {
        let dir = TempDir::new("upload-command");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        state.init_local().expect("init");
        let local_id = uuid::Uuid::now_v7().to_string();
        let write = state
            .create(
                "account",
                json!({
                    "id": local_id,
                    "name": "Uploaded cash",
                    "type": "cash",
                    "currency": "EUR",
                }),
            )
            .expect("create");

        let mut api = FakeApi {
            bootstrap: Some(BootstrapResponse {
                accounts: vec![account_payload(
                    ACCOUNT_ID,
                    "Uploaded cash",
                    "2026-12-01T00:00:00.000Z",
                )],
                last_seq: 9,
                ..BootstrapResponse::default()
            }),
            ..FakeApi::default()
        };
        let pending = inspect(&dir)
            .pending_mutations(100)
            .expect("the outbox must read");
        assert_eq!(pending.len(), 9, "the seed plus the new account are queued");
        let mut applied = PushResponse::default();
        for mutation in pending {
            applied.applied.push(AppliedMutation {
                mutation_id: mutation.mutation_id,
                entity_id: mutation.entity_id,
                version: 1,
                seq: None,
                duplicate: false,
            });
        }
        assert!(
            applied
                .applied
                .iter()
                .any(|entry| entry.entity_id == write.entity_id),
            "the new account is part of the upload"
        );
        api.pushes.push_back(applied);
        api.pulls.push_back(PullResponse {
            next_seq: 9,
            ..PullResponse::default()
        });

        let report = state.upload_with(&mut api).expect("the upload must finish");
        assert_eq!(
            report,
            SyncReport {
                bootstrapped: true,
                pushed: 9,
                pulled: 0,
                conflicts: 0,
            }
        );
        assert!(
            api.pushed_batches.iter().any(|batch| *batch > 0),
            "the upload must push the queued mutations"
        );
        assert_eq!(
            state.profile().expect("profile").expect("profile").mode,
            "local",
            "the upload keeps the local profile until the web confirms"
        );
    }

    #[test]
    fn server_empty_requires_all_seven_lists_to_be_empty() {
        let dir = TempDir::new("server-empty-command");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));

        let mut api = FakeApi::default();
        assert!(
            state.server_empty_with(&mut api).expect("empty server"),
            "a default bootstrap is an empty server"
        );

        let mut api = FakeApi {
            bootstrap: Some(BootstrapResponse {
                goals: vec![json!({ "id": GOAL_ID })],
                ..BootstrapResponse::default()
            }),
            ..FakeApi::default()
        };
        assert!(
            !state.server_empty_with(&mut api).expect("populated server"),
            "a single goal means the server already has data"
        );

        let mut api = FakeApi {
            bootstrap: Some(BootstrapResponse {
                fx_rates: vec![json!({ "id": "0194f0a0-0000-7000-8000-0000000000e1" })],
                ..BootstrapResponse::default()
            }),
            ..FakeApi::default()
        };
        assert!(
            !state.server_empty_with(&mut api).expect("populated server"),
            "a single fx rate means the server already has data"
        );
    }

    #[test]
    fn use_server_replaces_the_local_ledger_and_flips_the_profile() {
        let dir = TempDir::new("use-server-command");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        let local = state.init_local().expect("init");

        let mut api = FakeApi {
            bootstrap: Some(BootstrapResponse {
                accounts: vec![account_payload(
                    ACCOUNT_ID,
                    "Server checking",
                    "2026-12-01T00:00:00.000Z",
                )],
                last_seq: 11,
                ..BootstrapResponse::default()
            }),
            ..FakeApi::default()
        };
        let profile = state
            .use_server_with(&mut api)
            .expect("the server snapshot must be adopted");
        assert_eq!(profile.mode, "server");
        assert_eq!(profile.profile_id, local.profile_id);

        let store = inspect(&dir);
        assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
        assert_eq!(store.count_active(Entity::Category).expect("categories"), 0);
        assert_eq!(store.pending_count().expect("pending"), 0);
        assert_eq!(store.last_seq().expect("cursor"), 11);
    }

    #[test]
    fn login_rejects_a_bad_server_url_and_missing_credentials_without_echoing_them() {
        let error = login_to_server("http://fin.example.test", "demo@example.com", "s3cr3t-pass")
            .expect_err("plain http outside loopback must be rejected");
        assert!(matches!(error, CommandError::Connect(_)), "{error:?}");
        assert!(!error.to_string().contains("s3cr3t-pass"));

        for (email, password) in [("", "s3cr3t-pass"), ("demo@example.com", "")] {
            let error = login_to_server("https://fin.example.test", email, password)
                .expect_err("missing credentials must be rejected");
            assert!(matches!(error, CommandError::Connect(_)), "{error:?}");
            assert!(!error.to_string().contains("s3cr3t-pass"));
        }
    }

    #[test]
    fn an_unavailable_store_answers_the_profile_commands_with_a_typed_error() {
        const TOKEN: &str = "s3cr3t-access-token-0123456789";
        let state = LocalState::unavailable();

        assert_eq!(state.profile(), Err(CommandError::Unavailable));
        assert_eq!(state.init_local(), Err(CommandError::Unavailable));
        assert_eq!(
            state.set_base_currency("EUR"),
            Err(CommandError::Unavailable)
        );
        assert_eq!(
            state.upload("https://fin.example.test", TOKEN),
            Err(CommandError::Unavailable)
        );
        assert_eq!(
            state.use_server("https://fin.example.test", TOKEN),
            Err(CommandError::Unavailable)
        );
    }

    #[test]
    fn list_pages_past_the_first_five_hundred_rows() {
        let dir = TempDir::new("list-pages-command");
        let mut store = LocalStore::open(dir.db()).expect("open");
        let ids: Vec<String> = (0..600)
            .map(|index| format!("0194f0a0-0000-7000-8000-{index:012x}"))
            .collect();
        let changes: Vec<fin_desktop_local::RemoteChange> = ids
            .iter()
            .enumerate()
            .map(|(index, id)| fin_desktop_local::RemoteChange {
                seq: i64::try_from(index).expect("index fits") + 1,
                entity: Entity::Account,
                entity_id: id.clone(),
                op: MutationOp::Create,
                version: 1,
                payload: json!({
                    "id": id,
                    "name": format!("Account {index:03}"),
                    "type": "checking",
                    "currency": "EUR",
                    "institution": null,
                    "opening_balance_minor": 0,
                    "archived_at": null,
                    "version": 1,
                    "created_at": format!("2026-01-01T00:{:02}:{:02}.000Z", index / 60, index % 60),
                    "updated_at": format!("2026-01-01T00:{:02}:{:02}.000Z", index / 60, index % 60),
                    "deleted_at": null
                }),
            })
            .collect();
        store
            .apply_batch(&changes, 600)
            .expect("the large mirror must apply");
        let state = LocalState::new(store);

        assert_eq!(state.list("account").expect("default").len(), 500);
        let first = state.list_page("account", 500, 0).expect("first page");
        let second = state.list_page("account", 500, 500).expect("second page");
        assert_eq!(first.len(), 500);
        assert_eq!(second.len(), 100);
        assert_eq!(first[0]["id"], json!(ids[0]));
        assert_eq!(second[0]["id"], json!(ids[500]));
        assert_eq!(second[99]["id"], json!(ids[599]));

        let error = state
            .list_page("account", 0, 0)
            .expect_err("a zero page size must be rejected");
        assert!(
            matches!(error, CommandError::InvalidPayload(_)),
            "unexpected error: {error:?}"
        );
        assert!(
            error.to_string().contains("between 1 and 500"),
            "the error names the bounds: {error}"
        );
        assert_eq!(
            state.list_page("account", 501, 0).expect_err("too large"),
            CommandError::InvalidPayload(format!("a page size must be between 1 and {LIST_LIMIT}"))
        );
        assert_eq!(
            state.list("account").expect("the store still reads").len(),
            500
        );
    }

    #[test]
    fn upload_surfaces_a_conflict_and_keeps_the_local_ledger() {
        let dir = TempDir::new("upload-conflict-command");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        state.init_local().expect("init");
        let pending = inspect(&dir)
            .pending_mutations(100)
            .expect("the outbox must read");
        assert_eq!(pending.len(), 8, "the seed is queued");

        let mut response = PushResponse::default();
        for (index, mutation) in pending.into_iter().enumerate() {
            if index == 0 {
                response.conflicts.push(ConflictEntry {
                    mutation_id: mutation.mutation_id,
                    server_version: Some(2),
                    server_payload: None,
                    reason: "version_conflict".to_string(),
                });
            } else {
                response.applied.push(AppliedMutation {
                    mutation_id: mutation.mutation_id,
                    entity_id: mutation.entity_id,
                    version: 1,
                    seq: None,
                    duplicate: false,
                });
            }
        }
        let mut api = FakeApi {
            bootstrap: Some(BootstrapResponse {
                accounts: vec![account_payload(
                    ACCOUNT_ID,
                    "Theirs",
                    "2026-12-01T00:00:00.000Z",
                )],
                last_seq: 5,
                ..BootstrapResponse::default()
            }),
            ..FakeApi::default()
        };
        api.pushes.push_back(response);

        let error = state
            .upload_with(&mut api)
            .expect_err("a conflicted upload must fail");
        let CommandError::Sync(message) = &error else {
            panic!("unexpected error: {error:?}");
        };
        assert!(
            message.contains("1 mutation(s)"),
            "the error names the conflict count: {message}"
        );
        assert!(
            message.contains("local ledger and profile were kept"),
            "the error says the device copy survived: {message}"
        );
        assert_eq!(
            api.pushed_batches.len(),
            1,
            "the upload stops after the first refused batch"
        );

        let store = inspect(&dir);
        assert_eq!(store.count_active(Entity::Account).expect("accounts"), 1);
        assert_eq!(store.count_active(Entity::Category).expect("categories"), 7);
        assert_eq!(
            store.profile().expect("profile").expect("profile").mode,
            fin_desktop_local::ProfileMode::Local
        );
        assert_eq!(store.conflict_count().expect("conflicts"), 1);
        assert_eq!(store.pending_count().expect("pending"), 0);
        assert!(!store.bootstrap_done().expect("bootstrap marker"));
        assert!(
            !api.pushed_batches.is_empty(),
            "the push ran before the upload stopped"
        );
    }

    const BACKUP_PROFILE_ID: &str = "0194f0a0-0000-7000-8000-0000000000c9";
    const BACKUP_BUDGET_ID: &str = "0194f0a0-0000-7000-8000-0000000000ca";

    /// A local state with the seeded starter ledger.
    fn local_state(dir: &TempDir) -> LocalState {
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        state
            .init_local()
            .expect("the local profile must initialize");
        state
    }

    /// One complete document the restore accepts.
    fn backup_text() -> String {
        json!({
            "app": "fin",
            "kind": "fin-local-backup",
            "schema_version": 1,
            "exported_at": "2026-12-14T10:00:00.000Z",
            "app_version": "0.1.3",
            "profile": { "profile_id": BACKUP_PROFILE_ID, "base_currency": "GBP" },
            "accounts": [account_payload(ACCOUNT_ID, "Backup", "2026-12-01T00:00:00.000Z")],
            "categories": [{
                "id": CATEGORY_ID,
                "parent_id": null,
                "name": "Food",
                "kind": "expense",
                "color": null,
                "version": 1,
                "created_at": "2026-12-01T00:00:00.000Z",
                "updated_at": "2026-12-01T00:00:00.000Z"
            }],
            "transactions": [],
            "subscriptions": [],
            "budgets": [{
                "id": BACKUP_BUDGET_ID,
                "category_id": CATEGORY_ID,
                "period": "month",
                "amount_minor": 10_000,
                "currency": "GBP",
                "rollover": false,
                "version": 1,
                "created_at": "2026-12-02T00:00:00.000Z",
                "updated_at": "2026-12-02T00:00:00.000Z"
            }],
            "goals": []
        })
        .to_string()
    }

    #[test]
    fn the_backup_commands_export_preview_and_restore() {
        let dir = TempDir::new("backup-commands");
        let state = local_state(&dir);

        let export = state.export_backup().expect("the export must succeed");
        assert!(
            export.file_name.starts_with("fin-backup-") && export.file_name.ends_with(".json"),
            "the file name is dated, got {}",
            export.file_name
        );
        assert_eq!(export.document["kind"], json!("fin-local-backup"));
        assert_eq!(
            serde_json::to_value(&export).expect("serialize"),
            json!({
                "file_name": export.file_name,
                "document": export.document,
            }),
            "the webview contract is the snake_case field names"
        );

        let contents = backup_text();
        let preview = state.preview_backup(&contents).expect("the preview");
        assert_eq!(preview.base_currency, "GBP");
        assert_eq!(preview.counts.accounts, 1);
        assert_eq!(preview.counts.categories, 1);
        assert_eq!(preview.counts.budgets, 1);
        assert_eq!(preview.counts.transactions, 0);

        let report = state.restore_backup(&contents).expect("the restore");
        assert_eq!(report.profile.mode, "local");
        assert_eq!(report.profile.base_currency, "GBP");
        assert_eq!(report.counts.budgets, 1);
        assert_eq!(
            serde_json::to_value(&report).expect("serialize"),
            json!({
                "profile": {
                    "mode": "local",
                    "profile_id": report.profile.profile_id,
                    "base_currency": "GBP",
                    "created_at": report.profile.created_at,
                },
                "counts": {
                    "accounts": 1,
                    "categories": 1,
                    "transactions": 0,
                    "subscriptions": 0,
                    "budgets": 1,
                    "goals": 0,
                    "fx_rates": 0,
                },
            }),
            "the webview contract is the snake_case field names"
        );

        let status = state.status().expect("status");
        assert_eq!(status.pending, 3, "one create per restored row");
        assert_eq!(status.last_seq, 0);
        assert!(!status.bootstrap_done);
    }

    #[test]
    fn the_backup_commands_refuse_a_server_profile() {
        let dir = TempDir::new("backup-commands-server");
        let state = LocalState::new(bootstrapped_store(&dir));

        for error in [
            state.export_backup().expect_err("the export must fail"),
            state
                .preview_backup(&backup_text())
                .expect_err("the preview must fail"),
            state
                .restore_backup(&backup_text())
                .expect_err("the restore must fail"),
        ] {
            assert_eq!(error, CommandError::NotLocalProfile);
            assert!(
                error.to_string().contains("server export"),
                "the message points at the server export, got {error}"
            );
        }
    }

    #[test]
    fn the_backup_commands_answer_an_unavailable_store() {
        let state = LocalState::unavailable();
        assert_eq!(state.export_backup(), Err(CommandError::Unavailable));
        assert_eq!(
            state.preview_backup(&backup_text()),
            Err(CommandError::Unavailable)
        );
        assert_eq!(
            state.restore_backup(&backup_text()),
            Err(CommandError::Unavailable)
        );
    }

    #[test]
    fn an_invalid_backup_reaches_the_webview_as_a_typed_message() {
        let dir = TempDir::new("backup-commands-invalid");
        let state = local_state(&dir);

        let error = state
            .restore_backup(
                &json!({
                    "app": "fin",
                    "kind": "fin-local-backup",
                    "schema_version": 1,
                    "exported_at": "2026-12-14T10:00:00.000Z",
                    "app_version": "0.1.3",
                    "profile": { "profile_id": BACKUP_PROFILE_ID, "base_currency": "EUR" },
                    "accounts": [],
                    "categories": [],
                    "transactions": [{
                        "id": "0194f0a0-0000-7000-8000-0000000000f1",
                        "account_id": "0194f0a0-0000-7000-8000-0000000000ff",
                        "date": "2026-12-02",
                        "amount_minor": -100,
                        "currency": "EUR",
                        "version": 1,
                        "created_at": "2026-12-02T00:00:00.000Z",
                        "updated_at": "2026-12-02T00:00:00.000Z"
                    }],
                    "subscriptions": [],
                    "budgets": [],
                    "goals": []
                })
                .to_string(),
            )
            .expect_err("the orphan transaction must be rejected");
        let CommandError::InvalidBackup(message) = &error else {
            panic!("unexpected error: {error:?}");
        };
        assert!(
            message.contains("transactions[0].account_id"),
            "the message names the row, got {message}"
        );
        assert_eq!(
            error.to_string(),
            format!("invalid backup: {message}"),
            "the webview receives one prefixed line"
        );

        let status = state.status().expect("status");
        assert_eq!(
            status.pending, 8,
            "the rejected restore kept the seed outbox"
        );
    }

    #[test]
    fn the_backup_commands_encrypt_with_a_passphrase_and_require_it_to_restore() {
        let dir = TempDir::new("backup-commands-encrypted");
        let state = local_state(&dir);

        let export = state
            .export_backup_with_passphrase(Some("correct horse battery staple"))
            .expect("the encrypted export must succeed");
        assert_eq!(export.document["kind"], json!("fin-local-backup"));
        assert_eq!(export.document["schema_version"], json!(2));
        assert_eq!(export.document["encryption"]["alg"], json!("AES-256-GCM"));
        assert_eq!(
            export.document["encryption"]["kdf"],
            json!("PBKDF2-HMAC-SHA256")
        );
        assert_eq!(export.document["encryption"]["iterations"], json!(600000));
        assert!(
            export.document["encryption"].get("salt").is_some()
                && export.document["encryption"].get("nonce").is_some()
                && export.document["ciphertext"].is_string(),
            "the envelope carries salt, nonce and ciphertext"
        );
        assert!(
            !serde_json::to_string(&export.document)
                .expect("serialize")
                .contains("Cash"),
            "the encrypted document must not expose the ledger rows"
        );

        let contents = serde_json::to_string(&export.document).expect("serialize");
        let error = state
            .preview_backup_with_passphrase(&contents, Some("wrong"))
            .expect_err("a wrong passphrase must be rejected");
        assert_eq!(error, CommandError::WrongPassphrase);
        assert_eq!(error.to_string(), WRONG_PASSPHRASE_MESSAGE);
        assert_eq!(
            serde_json::to_value(&error).expect("serialize"),
            json!(WRONG_PASSPHRASE_MESSAGE),
            "the webview receives the stable wrong-passphrase line"
        );

        let error = state
            .preview_backup_with_passphrase(&contents, None)
            .expect_err("a missing passphrase must be rejected");
        assert!(matches!(error, CommandError::InvalidBackup(_)), "{error:?}");
        assert!(
            error.to_string().contains("passphrase")
                && error.to_string().contains("encrypted"),
            "the error explains that a passphrase is needed: {error}"
        );

        let preview = state
            .preview_backup_with_passphrase(&contents, Some("correct horse battery staple"))
            .expect("the encrypted preview must succeed");
        assert!(preview.encrypted);
        assert_eq!(
            serde_json::to_value(&preview).expect("serialize")["encrypted"],
            json!(true),
            "the webview learns that the file is encrypted"
        );

        let report = state
            .restore_backup_with_passphrase(&contents, Some("correct horse battery staple"))
            .expect("the encrypted restore must succeed");
        assert_eq!(report.profile.mode, "local");
        assert!(report.counts.accounts > 0);

        let plaintext = state.export_backup().expect("the v1 export must work");
        assert_eq!(plaintext.document["schema_version"], json!(1));
        let plaintext_contents = serde_json::to_string(&plaintext.document).expect("serialize");
        let plaintext_preview = state
            .preview_backup(&plaintext_contents)
            .expect("the v1 preview must work");
        assert!(!plaintext_preview.encrypted);
        assert_eq!(
            serde_json::to_value(&plaintext_preview).expect("serialize")["encrypted"],
            json!(false)
        );
    }

    const LOGIN_RESPONSE: &str = r#"{"user":{"id":"0194f0a0-0000-7000-8000-0000000000aa","email":"demo@example.com","base_currency":"EUR","created_at":"2026-01-01T00:00:00Z"},"tokens":{"access_token":"access-token-0123456789","refresh_token":"refresh-token-0123456789","token_type":"bearer","expires_in":900}}"#;
    const REFRESH_RESPONSE: &str = r#"{"access_token":"access-token-new-0123456789","refresh_token":"refresh-token-rotated-0123456789","token_type":"bearer","expires_in":900}"#;
    const ME_RESPONSE: &str = r#"{"id":"0194f0a0-0000-7000-8000-0000000000aa","email":"demo@example.com","base_currency":"EUR","created_at":"2026-01-01T00:00:00Z"}"#;
    const UNAUTHORIZED_RESPONSE: &str = r#"{"error":{"code":"unauthorized","message":"refresh token has been revoked","details":{},"request_id":null}}"#;

    fn io_find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
        haystack
            .windows(needle.len())
            .position(|window| window == needle)
    }

    fn read_http_request(stream: &mut std::net::TcpStream) -> String {
        stream
            .set_read_timeout(Some(Duration::from_secs(10)))
            .expect("a read timeout must be set");
        let mut buffer = Vec::new();
        let mut chunk = [0_u8; 4096];
        loop {
            let Some(position) = io_find(&buffer, b"\r\n\r\n") else {
                let read = stream.read(&mut chunk).expect("the request must read");
                if read == 0 {
                    return String::from_utf8_lossy(&buffer).into_owned();
                }
                buffer.extend_from_slice(&chunk[..read]);
                continue;
            };
            let header_end = position + 4;
            let head = String::from_utf8_lossy(&buffer[..position]).to_string();
            let length = head
                .lines()
                .find_map(|line| {
                    let (name, value) = line.split_once(':')?;
                    if !name.trim().eq_ignore_ascii_case("content-length") {
                        return None;
                    }
                    value.trim().parse::<usize>().ok()
                })
                .unwrap_or(0);
            while buffer.len() < header_end + length {
                let read = stream.read(&mut chunk).expect("the body must read");
                if read == 0 {
                    break;
                }
                buffer.extend_from_slice(&chunk[..read]);
            }
            return String::from_utf8_lossy(&buffer).into_owned();
        }
    }

    fn serve_http(
        responses: Vec<(&'static str, &'static str)>,
    ) -> (String, JoinHandle<Vec<String>>) {
        let listener = TcpListener::bind("127.0.0.1:0").expect("the mock server must bind");
        let address = listener.local_addr().expect("the mock server address");
        listener
            .set_nonblocking(true)
            .expect("the listener must be nonblocking");
        let handle = thread::spawn(move || {
            let mut requests = Vec::new();
            for (status, body) in responses {
                let deadline = Instant::now() + Duration::from_secs(10);
                let mut stream = loop {
                    match listener.accept() {
                        Ok((stream, _)) => {
                            // Windows accepted sockets inherit nonblocking mode.
                            stream
                                .set_nonblocking(false)
                                .expect("the connection must switch to blocking");
                            break stream;
                        }
                        Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                            assert!(Instant::now() < deadline, "the client never connected");
                            thread::sleep(Duration::from_millis(5));
                        }
                        Err(error) => panic!("the mock server cannot accept: {error}"),
                    }
                };
                let request = read_http_request(&mut stream);
                requests.push(request);
                let response = format!(
                    "HTTP/1.1 {status}\r\ncontent-type: application/json\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{body}",
                    body.len()
                );
                stream
                    .write_all(response.as_bytes())
                    .expect("the response must write");
                stream.flush().expect("the response must flush");
            }
            requests
        });
        (format!("http://{address}"), handle)
    }

    fn credential_state(
        dir: &TempDir,
        credentials: Arc<MemoryCredentialStore>,
    ) -> LocalState {
        LocalState::new_with_credentials(
            LocalStore::open(dir.db()).expect("open"),
            credentials,
        )
    }

    #[test]
    fn server_credentials_keep_only_refresh_token_url_and_email_in_the_store() {
        let dir = TempDir::new("credentials-store");
        let fake = Arc::new(MemoryCredentialStore::new());
        let state = credential_state(&dir, fake.clone());

        state
            .save_server_credentials(
                "https://fin.example.test",
                "demo@example.com",
                "refresh-token-0123456789",
            )
            .expect("saving credentials must succeed");
        let stored = fake.stored().expect("the fake holds the session");
        assert_eq!(stored.base_url, "https://fin.example.test");
        assert_eq!(stored.email, "demo@example.com");
        assert_eq!(stored.refresh_token, "refresh-token-0123456789");
        let json = serde_json::to_string(&stored).expect("serialize");
        assert!(!json.contains("access_token"), "{json}");
        assert!(
            !format!("{stored:?}").contains("refresh-token-0123456789"),
            "the debug rendering must redact the refresh token"
        );

        state.clear_credentials().expect("clearing must succeed");
        assert!(fake.stored().is_none());
    }

    #[test]
    fn keyring_unavailable_is_a_typed_error_and_never_falls_back_to_plaintext() {
        let dir = TempDir::new("credentials-unavailable");
        let fake = Arc::new(MemoryCredentialStore::unavailable());
        let state = credential_state(&dir, fake.clone());

        let error = state
            .save_server_credentials("https://fin.example.test", "demo@example.com", "refresh")
            .expect_err("the unavailable keyring must fail the save");
        assert!(
            matches!(error, CommandError::CredentialsUnavailable(_)),
            "unexpected error: {error:?}"
        );
        assert!(
            error.to_string().contains("keyring"),
            "the typed error names the keyring: {error}"
        );
        let error = state
            .clear_credentials()
            .expect_err("the unavailable keyring must fail the clear");
        assert!(matches!(error, CommandError::CredentialsUnavailable(_)));
        let error = state
            .refresh_session()
            .expect_err("the unavailable keyring must fail the refresh");
        assert!(matches!(error, CommandError::CredentialsUnavailable(_)));
        let error = state
            .restore_session()
            .expect_err("the unavailable keyring must fail the restore");
        assert!(matches!(error, CommandError::CredentialsUnavailable(_)));
        assert!(fake.stored().is_none());

        let files: Vec<String> = fs::read_dir(&dir.path)
            .expect("the temp dir must read")
            .filter_map(Result::ok)
            .map(|entry| entry.file_name().to_string_lossy().into_owned())
            .filter(|name| !name.starts_with("fin.db"))
            .collect();
        assert!(
            files.is_empty(),
            "no plaintext credential file may be written: {files:?}"
        );
    }

    #[test]
    fn a_keyring_failure_on_login_still_signs_in_with_a_memory_only_notice() {
        let dir = TempDir::new("credentials-login-unavailable");
        let (base_url, handle) = serve_http(vec![("200 OK", LOGIN_RESPONSE)]);
        let fake = Arc::new(MemoryCredentialStore::unavailable());
        let state = credential_state(&dir, fake.clone());

        let login = state
            .login(&base_url, "demo@example.com", "secret")
            .expect("the login must succeed without the keyring");
        handle.join().expect("the mock server must finish");

        assert_eq!(login.user.email, "demo@example.com");
        assert_eq!(login.tokens.access_token, "access-token-0123456789");
        assert!(!login.credentials_persisted);
        let notice = login.credentials_notice.as_deref().unwrap_or_default();
        assert!(
            notice.contains("keyring") && notice.contains("memory"),
            "the notice must explain the memory-only session: {notice}"
        );
        assert!(fake.stored().is_none());
    }

    #[test]
    fn login_persists_the_refresh_token_base_url_and_email_in_the_keyring() {
        let dir = TempDir::new("credentials-login");
        let (base_url, handle) = serve_http(vec![("200 OK", LOGIN_RESPONSE)]);
        let fake = Arc::new(MemoryCredentialStore::new());
        let state = credential_state(&dir, fake.clone());

        let login = state
            .login(&format!("{base_url}/"), "demo@example.com", "secret")
            .expect("the login must succeed");
        handle.join().expect("the mock server must finish");

        assert!(login.credentials_persisted);
        assert!(login.credentials_notice.is_none());
        let stored = fake.stored().expect("the login must persist credentials");
        assert_eq!(stored.base_url, base_url);
        assert_eq!(stored.email, "demo@example.com");
        assert_eq!(stored.refresh_token, "refresh-token-0123456789");
        let json = serde_json::to_string(&stored).expect("serialize");
        assert!(
            !json.contains("access-token-0123456789"),
            "the access token must never be persisted: {json}"
        );
        assert!(
            !format!("{login:?}").contains("access-token-0123456789")
                && !format!("{login:?}").contains("refresh-token-0123456789"),
            "no token may surface in Debug output"
        );
    }

    #[test]
    fn refresh_rotates_the_keyring_refresh_token_and_clears_it_on_401() {
        let dir = TempDir::new("credentials-refresh");
        let (base_url, handle) = serve_http(vec![("200 OK", REFRESH_RESPONSE)]);
        let fake = Arc::new(MemoryCredentialStore::new());
        let state = credential_state(&dir, fake.clone());
        state
            .save_server_credentials(&base_url, "demo@example.com", "refresh-token-0123456789")
            .expect("save");

        let refreshed = state
            .refresh_session()
            .expect("the refresh must succeed")
            .expect("a stored session must refresh");
        handle.join().expect("the mock server must finish");
        assert_eq!(refreshed.access_token, "access-token-new-0123456789");
        assert_eq!(refreshed.base_url, base_url);
        assert!(refreshed.credentials_persisted);
        let stored = fake.stored().expect("the rotated token must be stored");
        assert_eq!(stored.refresh_token, "refresh-token-rotated-0123456789");
        assert_eq!(stored.email, "demo@example.com");
        assert_eq!(stored.base_url, base_url);
        assert!(
            !format!("{refreshed:?}").contains("access-token-new-0123456789"),
            "the refreshed view must redact the access token"
        );

        let (base_url, handle) = serve_http(vec![("401 Unauthorized", UNAUTHORIZED_RESPONSE)]);
        state
            .save_server_credentials(&base_url, "demo@example.com", "revoked-refresh")
            .expect("save");
        let error = state
            .refresh_session()
            .expect_err("a 401 refresh must clear the session");
        handle.join().expect("the mock server must finish");
        assert_eq!(error, CommandError::SessionExpired);
        assert_eq!(error.to_string(), "the server session has expired; sign in again");
        assert!(fake.stored().is_none(), "a 401 must clear the keyring");
    }

    #[test]
    fn restore_session_refreshes_and_reads_the_user_then_rotates_the_keyring() {
        let dir = TempDir::new("credentials-restore");
        let (base_url, handle) = serve_http(vec![
            ("200 OK", REFRESH_RESPONSE),
            ("200 OK", ME_RESPONSE),
        ]);
        let fake = Arc::new(MemoryCredentialStore::new());
        fake.save(&StoredServerCredentials::new(
            &base_url,
            "demo@example.com",
            "refresh-token-0123456789",
        ))
        .expect("seed fake");
        let state = credential_state(&dir, fake.clone());

        let restored = state
            .restore_session()
            .expect("the restore must succeed")
            .expect("a session must be returned");
        let requests = handle.join().expect("the mock server must finish");
        assert_eq!(requests.len(), 2);
        assert!(requests[0].starts_with("POST /v1/auth/refresh HTTP/1.1"));
        assert!(requests[1].starts_with("GET /v1/me HTTP/1.1"));

        assert_eq!(restored.user.email, "demo@example.com");
        assert_eq!(restored.access_token, "access-token-new-0123456789");
        assert_eq!(restored.base_url, base_url);
        assert!(restored.credentials_persisted);
        assert!(restored.credentials_notice.is_none());
        assert!(
            !format!("{restored:?}").contains("access-token-new-0123456789"),
            "the restored view must redact the access token"
        );
        let stored = fake.stored().expect("the rotated token must be stored");
        assert_eq!(stored.refresh_token, "refresh-token-rotated-0123456789");
        let json = serde_json::to_string(&stored).expect("serialize");
        assert!(!json.contains("access-token-new-0123456789"));

        let fake_empty = Arc::new(MemoryCredentialStore::new());
        let state_empty = credential_state(&dir, fake_empty);
        assert_eq!(
            state_empty.restore_session().expect("empty restore"),
            None
        );

        let (base_url, handle) = serve_http(vec![("401 Unauthorized", UNAUTHORIZED_RESPONSE)]);
        fake.save(&StoredServerCredentials::new(
            &base_url,
            "demo@example.com",
            "revoked-refresh",
        ))
        .expect("seed fake");
        assert_eq!(
            state.restore_session().expect("a 401 is no session"),
            None
        );
        handle.join().expect("the mock server must finish");
        assert!(fake.stored().is_none(), "a 401 must clear the keyring");
    }

    #[test]
    fn a_transport_failure_keeps_the_stored_credentials_for_a_later_retry() {
        let dir = TempDir::new("credentials-transport");
        let fake = Arc::new(MemoryCredentialStore::new());
        fake.save(&StoredServerCredentials::new(
            "http://127.0.0.1:1",
            "demo@example.com",
            "refresh-token-0123456789",
        ))
        .expect("seed fake");
        let state = credential_state(&dir, fake.clone());

        let error = state
            .restore_session()
            .expect_err("the refused connection must fail the restore");
        assert!(matches!(error, CommandError::Connect(_)), "{error:?}");
        assert_eq!(
            fake.stored().expect("the token must survive a network failure"),
            StoredServerCredentials::new(
                "http://127.0.0.1:1",
                "demo@example.com",
                "refresh-token-0123456789",
            )
        );
        assert!(
            !error.to_string().contains("refresh-token-0123456789"),
            "the error must not echo the refresh token: {error}"
        );
    }

    #[test]
    fn local_fx_rate_commands_create_update_list_and_delete_through_the_generic_commands() {
        let dir = TempDir::new("fx-rate-commands");
        let state = LocalState::new(LocalStore::open(dir.db()).expect("open"));
        let entity: Entity = "fx_rate".parse().expect("fx_rate entity");

        let created = state
            .create(
                "fx_rate",
                json!({
                    "from_currency": "EUR",
                    "to_currency": "USD",
                    "rate_date": "2026-12-01",
                    "rate_micros": 1_085_000_i64,
                }),
            )
            .expect("a valid fx_rate create must write");
        assert_eq!(created.version, 1);
        let row = state
            .get("fx_rate", &created.entity_id)
            .expect("the get command must run")
            .expect("the created fx rate must be readable");
        assert_eq!(row["from_currency"], json!("EUR"));
        assert_eq!(row["to_currency"], json!("USD"));
        assert_eq!(row["rate_date"], json!("2026-12-01"));
        assert_eq!(row["rate_micros"], json!(1_085_000_i64));
        let listed = state.list("fx_rate").expect("the list command must run");
        assert_eq!(listed.len(), 1);
        assert_eq!(listed[0]["id"], json!(created.entity_id));

        {
            let mut store = inspect(&dir);
            store
                .apply_push_result(
                    &[fin_desktop_local::AppliedPush {
                        mutation_id: created.mutation_id.clone(),
                        entity_id: created.entity_id.clone(),
                        version: 1,
                    }],
                    &[],
                )
                .expect("the create must land on the server");
        }

        let updated = state
            .update(
                "fx_rate",
                &created.entity_id,
                json!({ "rate_micros": 1_090_000_i64 }),
            )
            .expect("a valid fx_rate update must write");
        assert_eq!(updated.version, 2);
        let store = inspect(&dir);
        let pending = store
            .pending_for_entity(entity, &created.entity_id)
            .expect("pending lookup")
            .expect("the update must be queued");
        assert_eq!(pending.op, MutationOp::Update);
        assert_eq!(pending.base_version, 1);
        assert_eq!(pending.payload, json!({ "rate_micros": 1_090_000_i64 }));

        let invalid = state
            .create(
                "fx_rate",
                json!({
                    "from_currency": "EUR",
                    "to_currency": "EUR",
                    "rate_date": "2026-12-01",
                    "rate_micros": 1_000_000_i64,
                }),
            )
            .expect_err("a same-currency fx_rate must be rejected");
        assert!(
            matches!(invalid, CommandError::InvalidPayload(_)),
            "unexpected error: {invalid:?}"
        );
        let invalid_update = state
            .update("fx_rate", &created.entity_id, json!({ "rate_micros": 0 }))
            .expect_err("a zero rate must be rejected");
        assert!(
            matches!(invalid_update, CommandError::InvalidPayload(_)),
            "unexpected error: {invalid_update:?}"
        );
        assert_eq!(state.status().expect("status").pending, 1);

        let deleted = state
            .delete("fx_rate", &created.entity_id)
            .expect("a valid fx_rate delete must write");
        assert_eq!(deleted.version, 2);
        assert!(state.list("fx_rate").expect("list").is_empty());
        let store = inspect(&dir);
        let pending = store
            .pending_for_entity(entity, &created.entity_id)
            .expect("pending lookup")
            .expect("the delete must replace the update");
        assert_eq!(pending.op, MutationOp::Delete);
        assert_eq!(pending.base_version, 1);
    }

    struct FakeAiHttp {
        requests: Mutex<Vec<(String, String, serde_json::Value)>>,
    }

    impl AiHttpClient for FakeAiHttp {
        fn post_json(
            &self,
            provider: &str,
            url: &str,
            _headers: Vec<(String, String)>,
            body: &serde_json::Value,
        ) -> Result<fin_desktop_local::AiHttpResponse, AiChatError> {
            self.requests.lock().expect("requests lock").push((
                provider.to_string(),
                url.to_string(),
                body.clone(),
            ));
            Ok(fin_desktop_local::AiHttpResponse {
                status: 200,
                body: json!({
                    "choices": [{
                        "message": { "content": "ok" },
                        "finish_reason": "stop"
                    }],
                    "usage": { "prompt_tokens": 2, "completion_tokens": 1 }
                })
                .to_string(),
            })
        }
    }

    #[test]
    fn local_ai_commands_store_secrets_and_call_the_provider_bridge() {
        let dir = TempDir::new("ai-commands");
        let store = LocalStore::open(dir.db()).expect("open");
        let secrets = Arc::new(fin_desktop_local::MemoryAiSecretStore::new());
        let http = Arc::new(FakeAiHttp {
            requests: Mutex::new(Vec::new()),
        });
        let state = LocalState::new_with_ai(
            store,
            Arc::new(MemoryCredentialStore::new()),
            secrets.clone(),
            http.clone(),
        );
        state
            .save_ai_secret("local-1", "sk-secret-value")
            .expect("save must reach the keyring seam");
        assert!(secrets.has_secret("local-1"));

        let request = AiChatRequest {
            provider_id: "local-1".to_string(),
            provider: "openai".to_string(),
            model: "gpt-test".to_string(),
            base_url: None,
            messages: vec![fin_desktop_local::AiMessage {
                role: "user".to_string(),
                content: "Hello".to_string(),
                images: Vec::new(),
            }],
            max_tokens: Some(16),
            temperature: None,
            response_schema: None,
        };
        let response = state.ai_chat(&request).expect("chat must run");
        assert_eq!(response.text, "ok");
        assert_eq!(response.usage.total_tokens, 3);
        {
            let captured = http.requests.lock().expect("requests lock");
            assert_eq!(captured.len(), 1);
            assert_eq!(captured[0].0, "openai");
            assert_eq!(captured[0].1, "https://api.openai.com/v1/chat/completions");
            assert_eq!(captured[0].2["model"], json!("gpt-test"));
        }

        assert_eq!(
            state
                .ai_probe("local-1", "openai", "gpt-test", None)
                .expect("probe must run"),
            "gpt-test responded"
        );
        let unavailable = LocalState::new_with_ai(
            LocalStore::open(dir.db()).expect("reopen"),
            Arc::new(MemoryCredentialStore::new()),
            Arc::new(fin_desktop_local::MemoryAiSecretStore::unavailable()),
            http.clone(),
        );
        let error = unavailable
            .save_ai_secret("local-1", "sk-other")
            .expect_err("unavailable keyring must be typed");
        assert!(error.to_string().contains("OS keyring is unavailable"));
        assert!(!error.to_string().contains("sk-other"));

        state.delete_ai_secret("local-1").expect("delete");
        assert!(!secrets.has_secret("local-1"));
    }
}
