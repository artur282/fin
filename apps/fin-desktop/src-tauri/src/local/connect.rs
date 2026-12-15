//! Logging in to a Fin server from the desktop shell.
//!
//! The connect flow needs an access token once, to check that the server
//! account is empty and to push the local outbox. The client below owns
//! exactly one request, `POST /v1/auth/login`; the response carries the tokens
//! the webview keeps in memory for the session.
//!
//! Tokens are never logged, never stored in the local store and never part of
//! an error: a rejected login keeps only the status and a bounded excerpt of
//! the server's error envelope, and the `Debug` renderings of the token structs
//! are redacted so a future log line cannot leak them.

use std::fmt;
use std::time::Duration;

use reqwest::blocking::Client;
use serde::{Deserialize, Serialize};

use super::http::{decode, normalize_base_url};
use super::sync::{bounded, SyncError};

/// How long one login request may take.
const TIMEOUT: Duration = Duration::from_secs(20);
const USER_AGENT: &str = "fin-desktop-connect";
const DEVICE_NAME: &str = "Fin desktop";
const PLATFORM: &str = "desktop";

/// The authenticated user the server returns.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LoginUser {
    pub id: String,
    pub email: String,
    pub base_currency: String,
    pub created_at: String,
}

/// The token pair the server issues.
#[derive(Clone, PartialEq, Serialize, Deserialize)]
pub struct LoginTokens {
    pub access_token: String,
    pub refresh_token: String,
    pub token_type: String,
    pub expires_in: i64,
}

impl fmt::Debug for LoginTokens {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("LoginTokens")
            .field("token_type", &self.token_type)
            .field("expires_in", &self.expires_in)
            .finish_non_exhaustive()
    }
}

/// The `POST /v1/auth/login` response.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct LoginResponse {
    pub user: LoginUser,
    pub tokens: LoginTokens,
}

/// The login request body.
#[derive(Serialize)]
struct LoginRequest<'a> {
    email: &'a str,
    password: &'a str,
    device_name: &'a str,
    platform: &'a str,
}

/// The refresh request body. The browser flow uses the httpOnly cookie; the
/// desktop native client sends the keyring-held refresh token in the body.
#[derive(Serialize)]
struct RefreshRequest<'a> {
    refresh_token: &'a str,
}

/// A blocking client for the one auth request the connect flow makes.
pub struct ConnectHttpClient {
    base_url: String,
    client: Client,
}

impl fmt::Debug for ConnectHttpClient {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("ConnectHttpClient")
            .field("base_url", &self.base_url)
            .finish_non_exhaustive()
    }
}

impl ConnectHttpClient {
    /// Builds a client for a server base URL.
    pub fn new(base_url: impl Into<String>) -> Result<Self, SyncError> {
        let base_url = normalize_base_url(&base_url.into())?;
        let client = Client::builder()
            .user_agent(USER_AGENT)
            .timeout(TIMEOUT)
            .build()
            .map_err(|error| {
                SyncError::Transport(bounded(&format!("cannot build the HTTP client: {error}")))
            })?;
        Ok(Self { base_url, client })
    }

    /// The normalized server base URL this client dials.
    pub fn base_url(&self) -> &str {
        &self.base_url
    }

    /// Exchanges a refresh token for a new token pair.
    ///
    /// The server rotates the refresh token on every call; the caller persists
    /// the returned `refresh_token` before using the access token.
    pub fn refresh(&self, refresh_token: &str) -> Result<LoginTokens, SyncError> {
        let refresh_token = refresh_token.trim();
        if refresh_token.is_empty() {
            return Err(SyncError::Request(
                "a refresh token is required".to_string(),
            ));
        }
        let response = self
            .client
            .post(format!("{}/v1/auth/refresh", self.base_url))
            .json(&RefreshRequest { refresh_token })
            .send()
            .map_err(|error| {
                SyncError::Transport(bounded(&format!("the refresh request failed: {error}")))
            })?;
        decode(response, "refresh")
    }

    /// Reads the user for an access token through `GET /v1/me`.
    pub fn me(&self, access_token: &str) -> Result<LoginUser, SyncError> {
        let access_token = access_token.trim();
        if access_token.is_empty() {
            return Err(SyncError::Request(
                "an access token is required".to_string(),
            ));
        }
        let response = self
            .client
            .get(format!("{}/v1/me", self.base_url))
            .bearer_auth(access_token)
            .send()
            .map_err(|error| {
                SyncError::Transport(bounded(&format!("the profile request failed: {error}")))
            })?;
        decode(response, "profile")
    }

    /// Logs in and returns the user plus the token pair.
    pub fn login(&self, email: &str, password: &str) -> Result<LoginResponse, SyncError> {
        let email = email.trim();
        if email.is_empty() {
            return Err(SyncError::Request("an email is required".to_string()));
        }
        if password.is_empty() {
            return Err(SyncError::Request("a password is required".to_string()));
        }
        let response = self
            .client
            .post(format!("{}/v1/auth/login", self.base_url))
            .json(&LoginRequest {
                email,
                password,
                device_name: DEVICE_NAME,
                platform: PLATFORM,
            })
            .send()
            .map_err(|error| {
                SyncError::Transport(bounded(&format!("the login request failed: {error}")))
            })?;
        decode(response, "login")
    }
}

/// True when a bootstrap snapshot holds no financial data at all.
///
/// The upload contract is "empty server account": any non-empty list means the
/// account already has data and the local ledger must not be pushed into it.
pub fn snapshot_is_empty(snapshot: &super::BootstrapResponse) -> bool {
    snapshot.accounts.is_empty()
        && snapshot.categories.is_empty()
        && snapshot.transactions.is_empty()
        && snapshot.subscriptions.is_empty()
        && snapshot.budgets.is_empty()
        && snapshot.goals.is_empty()
        && snapshot.fx_rates.is_empty()
}
