//! Persistent desktop server credentials backed by the OS keyring.
//!
//! The desktop keeps one native server session across restarts: the refresh
//! token, the server base URL and the account email live in the OS keyring
//! under the `fin-desktop` service. The short-lived access token is never
//! stored here or anywhere on disk; it stays in memory for the running page.
//!
//! The store is behind the [`CredentialStore`] trait so the command layer can
//! be tested with an in-memory fake. When the keyring is unavailable the typed
//! [`CredentialError::Unavailable`] surfaces instead of falling back to a
//! plaintext file or SQLite row, and the caller keeps a memory-only session.

use std::fmt;
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

/// The OS keyring service name for Fin desktop credentials.
pub const KEYRING_SERVICE: &str = "fin-desktop";

/// The keyring account (user) name that holds the single server session.
pub const KEYRING_USERNAME: &str = "server-session";

/// The typed message when the OS keyring cannot be accessed.
pub const CREDENTIALS_UNAVAILABLE_MESSAGE: &str =
    "the OS keyring is unavailable; server credentials cannot be stored or restored";

/// The notice shown when a login succeeds but the keyring refused to save it.
pub const CREDENTIALS_NOT_SAVED_NOTICE: &str =
    "Server credentials could not be saved in the OS keyring; this session stays in memory until you sign out or restart.";

/// The refresh token, server URL and email persisted for a native session.
///
/// There is deliberately no access token field: the access token is memory-only.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StoredServerCredentials {
    pub base_url: String,
    pub email: String,
    pub refresh_token: String,
}

impl fmt::Debug for StoredServerCredentials {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("StoredServerCredentials")
            .field("base_url", &self.base_url)
            .field("email", &self.email)
            .field("refresh_token", &"<redacted>")
            .finish()
    }
}

impl StoredServerCredentials {
    /// Builds a credential payload, rejecting empty fields.
    pub fn new(
        base_url: impl Into<String>,
        email: impl Into<String>,
        refresh_token: impl Into<String>,
    ) -> Self {
        Self {
            base_url: base_url.into(),
            email: email.into(),
            refresh_token: refresh_token.into(),
        }
    }

    fn validate(&self) -> Result<(), CredentialError> {
        if self.base_url.trim().is_empty()
            || self.email.trim().is_empty()
            || self.refresh_token.trim().is_empty()
        {
            return Err(CredentialError::Invalid(
                "base URL, email and refresh token are required".to_string(),
            ));
        }
        Ok(())
    }
}

/// Why the credential store could not complete an operation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CredentialError {
    /// The OS keyring is missing, locked or denied access.
    Unavailable,
    /// The stored payload is malformed.
    Invalid(String),
}

impl fmt::Display for CredentialError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CredentialError::Unavailable => write!(formatter, "{CREDENTIALS_UNAVAILABLE_MESSAGE}"),
            CredentialError::Invalid(message) => {
                write!(
                    formatter,
                    "stored server credentials are invalid: {message}"
                )
            }
        }
    }
}

impl std::error::Error for CredentialError {}

/// The abstraction over the platform credential store.
pub trait CredentialStore: Send + Sync {
    /// Loads the single stored server session, or `None` when none exists.
    fn load(&self) -> Result<Option<StoredServerCredentials>, CredentialError>;
    /// Overwrites the stored server session with `credentials`.
    fn save(&self, credentials: &StoredServerCredentials) -> Result<(), CredentialError>;
    /// Removes the stored server session; clearing an absent entry succeeds.
    fn clear(&self) -> Result<(), CredentialError>;
}

/// The runtime OS keyring store, backed by the `keyring` crate.
///
/// The entry is opened per operation so a missing or locked keyring stays a
/// typed [`CredentialError::Unavailable`] instead of failing at startup.
pub struct KeyringCredentialStore {
    lock: Mutex<()>,
}

impl KeyringCredentialStore {
    /// Builds the runtime store. No keyring call happens until an operation.
    pub fn new() -> Self {
        Self {
            lock: Mutex::new(()),
        }
    }

    fn entry(&self) -> Result<keyring::Entry, CredentialError> {
        keyring::Entry::new(KEYRING_SERVICE, KEYRING_USERNAME)
            .map_err(|_| CredentialError::Unavailable)
    }
}

impl Default for KeyringCredentialStore {
    fn default() -> Self {
        Self::new()
    }
}

impl CredentialStore for KeyringCredentialStore {
    fn load(&self) -> Result<Option<StoredServerCredentials>, CredentialError> {
        let _guard = self.lock.lock().map_err(|_| CredentialError::Unavailable)?;
        let entry = self.entry()?;
        let payload = match entry.get_password() {
            Ok(payload) => payload,
            Err(keyring::Error::NoEntry) => return Ok(None),
            Err(_) => return Err(CredentialError::Unavailable),
        };
        let credentials: StoredServerCredentials = serde_json::from_str(&payload)
            .map_err(|error| CredentialError::Invalid(error.to_string()))?;
        credentials.validate()?;
        Ok(Some(credentials))
    }

    fn save(&self, credentials: &StoredServerCredentials) -> Result<(), CredentialError> {
        credentials.validate()?;
        let _guard = self.lock.lock().map_err(|_| CredentialError::Unavailable)?;
        let entry = self.entry()?;
        let payload = serde_json::to_string(credentials)
            .map_err(|error| CredentialError::Invalid(error.to_string()))?;
        entry
            .set_password(&payload)
            .map_err(|_| CredentialError::Unavailable)
    }

    fn clear(&self) -> Result<(), CredentialError> {
        let _guard = self.lock.lock().map_err(|_| CredentialError::Unavailable)?;
        let entry = self.entry()?;
        match entry.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
            Err(_) => Err(CredentialError::Unavailable),
        }
    }
}

/// In-memory fake of [`CredentialStore`] for tests and unavailable mode.
///
/// It can be switched to return [`CredentialError::Unavailable`] on every
/// operation to exercise the memory-only session path without touching a real
/// keyring.
pub struct MemoryCredentialStore {
    lock: Mutex<MemoryState>,
}

struct MemoryState {
    unavailable: bool,
    stored: Option<StoredServerCredentials>,
}

impl MemoryCredentialStore {
    /// An available in-memory store, initially empty.
    pub fn new() -> Self {
        Self {
            lock: Mutex::new(MemoryState {
                unavailable: false,
                stored: None,
            }),
        }
    }

    /// A store whose keyring is always unavailable.
    pub fn unavailable() -> Self {
        Self {
            lock: Mutex::new(MemoryState {
                unavailable: true,
                stored: None,
            }),
        }
    }

    /// Toggles the simulated keyring availability.
    pub fn set_unavailable(&self, unavailable: bool) {
        if let Ok(mut state) = self.lock.lock() {
            state.unavailable = unavailable;
        }
    }

    /// A copy of the currently stored credentials, for assertions.
    pub fn stored(&self) -> Option<StoredServerCredentials> {
        self.lock.lock().ok().and_then(|state| state.stored.clone())
    }
}

impl Default for MemoryCredentialStore {
    fn default() -> Self {
        Self::new()
    }
}

impl CredentialStore for MemoryCredentialStore {
    fn load(&self) -> Result<Option<StoredServerCredentials>, CredentialError> {
        let state = self.lock.lock().map_err(|_| CredentialError::Unavailable)?;
        if state.unavailable {
            return Err(CredentialError::Unavailable);
        }
        Ok(state.stored.clone())
    }

    fn save(&self, credentials: &StoredServerCredentials) -> Result<(), CredentialError> {
        credentials.validate()?;
        let mut state = self.lock.lock().map_err(|_| CredentialError::Unavailable)?;
        if state.unavailable {
            return Err(CredentialError::Unavailable);
        }
        state.stored = Some(credentials.clone());
        Ok(())
    }

    fn clear(&self) -> Result<(), CredentialError> {
        let mut state = self.lock.lock().map_err(|_| CredentialError::Unavailable)?;
        if state.unavailable {
            return Err(CredentialError::Unavailable);
        }
        state.stored = None;
        Ok(())
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_memory_store_round_trips_overwrites_and_clears() {
        let store = MemoryCredentialStore::new();
        assert_eq!(store.load().expect("load"), None);

        let first = StoredServerCredentials::new(
            "https://fin.example.test",
            "demo@example.com",
            "refresh-one",
        );
        store.save(&first).expect("save first");
        assert_eq!(store.load().expect("load"), Some(first.clone()));

        let rotated = StoredServerCredentials::new(
            "https://fin.example.test",
            "demo@example.com",
            "refresh-two",
        );
        store.save(&rotated).expect("save rotated");
        assert_eq!(store.load().expect("load"), Some(rotated.clone()));
        assert_eq!(store.stored(), Some(rotated));

        store.clear().expect("clear");
        assert_eq!(store.load().expect("load"), None);
        store.clear().expect("clearing an empty store succeeds");
    }

    #[test]
    fn an_unavailable_store_returns_the_typed_error() {
        let store = MemoryCredentialStore::unavailable();
        let credentials = StoredServerCredentials::new(
            "https://fin.example.test",
            "demo@example.com",
            "refresh-token",
        );
        assert_eq!(store.load(), Err(CredentialError::Unavailable));
        assert_eq!(store.save(&credentials), Err(CredentialError::Unavailable));
        assert_eq!(store.clear(), Err(CredentialError::Unavailable));
        assert!(
            CredentialError::Unavailable.to_string().contains("keyring"),
            "the typed error names the keyring"
        );
        assert_eq!(
            CredentialError::Unavailable.to_string(),
            CREDENTIALS_UNAVAILABLE_MESSAGE
        );

        store.set_unavailable(false);
        assert_eq!(store.load().expect("load"), None);
    }

    #[test]
    fn stored_credentials_never_carry_or_render_the_secret_fields() {
        assert_eq!(KEYRING_SERVICE, "fin-desktop");
        let credentials = StoredServerCredentials::new(
            "https://fin.example.test",
            "demo@example.com",
            "refresh-secret-token",
        );
        let rendered = format!("{credentials:?}");
        assert!(!rendered.contains("refresh-secret-token"), "{rendered}");
        assert!(rendered.contains("<redacted>"));
        assert!(
            !rendered.contains("access"),
            "no access token field: {rendered}"
        );

        let json = serde_json::to_value(&credentials).expect("serialize");
        let object = json.as_object().expect("object");
        assert_eq!(object.len(), 3);
        assert!(object.get("base_url").is_some());
        assert!(object.get("email").is_some());
        assert!(object.get("refresh_token").is_some());
        assert!(object.get("access_token").is_none());

        assert!(
            StoredServerCredentials::new("", "demo@example.com", "refresh")
                .validate()
                .is_err()
        );
        assert!(
            StoredServerCredentials::new("https://fin.example.test", "", "refresh")
                .validate()
                .is_err()
        );
        assert!(
            StoredServerCredentials::new("https://fin.example.test", "demo@example.com", "")
                .validate()
                .is_err()
        );
    }
}
