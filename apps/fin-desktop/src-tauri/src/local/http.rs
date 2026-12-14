//! Blocking HTTP transport for the sync endpoints.
//!
//! The client is built on the `reqwest` blocking API the updater already uses,
//! with rustls and JSON. It owns exactly three requests — bootstrap, push and
//! pull — and a base URL such as `https://fin.example.com`; every path lives
//! under `/v1/sync/`.
//!
//! The bearer token is held in memory and sent only as an `Authorization`
//! header. No error, no `Debug` rendering and no log line ever contains it: a
//! request failure keeps the URL (never the header), and a non-2xx response is
//! reduced to its status plus a single-line, length-bounded body excerpt.

use std::fmt;
use std::time::Duration;

use reqwest::blocking::{Client, RequestBuilder, Response};
use reqwest::Url;
use serde::de::DeserializeOwned;

use super::sync::{
    bounded, BootstrapResponse, PullResponse, PushRequest, PushResponse, SyncApi, SyncError,
    PUSH_BATCH,
};

/// How long one sync request may take.
const TIMEOUT: Duration = Duration::from_secs(20);
const USER_AGENT: &str = "fin-desktop-sync";

/// A blocking client for `/v1/sync/bootstrap|push|pull`.
pub struct SyncHttpClient {
    base_url: String,
    token: String,
    client: Client,
}

impl fmt::Debug for SyncHttpClient {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("SyncHttpClient")
            .field("base_url", &self.base_url)
            .finish_non_exhaustive()
    }
}

/// Normalizes a server base URL and enforces the transport rule.
///
/// HTTPS is required everywhere except a loopback host, so a bearer token can
/// never travel in plaintext across a network. The returned value has no
/// trailing slash, which makes `{base}/v1/...` unambiguous.
pub(crate) fn normalize_base_url(raw: &str) -> Result<String, SyncError> {
    let base_url = raw.trim().trim_end_matches('/').to_string();
    let parsed = Url::parse(&base_url).map_err(|error| {
        SyncError::Request(bounded(&format!("the base URL is not valid: {error}")))
    })?;
    let loopback = parsed
        .host_str()
        .map(|host| {
            let host = host.trim_start_matches('[').trim_end_matches(']');
            matches!(host, "localhost" | "127.0.0.1" | "::1")
        })
        .unwrap_or(false);
    match parsed.scheme() {
        "https" => {}
        "http" if loopback => {}
        "http" => {
            return Err(SyncError::Request(
                "plaintext http is only allowed for loopback hosts; use https".to_string(),
            ))
        }
        _ => {
            return Err(SyncError::Request(
                "the base URL must use http:// or https://".to_string(),
            ))
        }
    }
    Ok(base_url)
}

impl SyncHttpClient {
    /// Builds a client for a base URL and an access token.
    pub fn new(base_url: impl Into<String>, token: impl Into<String>) -> Result<Self, SyncError> {
        let base_url = normalize_base_url(&base_url.into())?;
        let token = token.into().trim().to_string();
        if token.is_empty() {
            return Err(SyncError::Request("a bearer token is required".to_string()));
        }
        let client = Client::builder()
            .user_agent(USER_AGENT)
            .timeout(TIMEOUT)
            .build()
            .map_err(|error| {
                SyncError::Transport(bounded(&format!("cannot build the HTTP client: {error}")))
            })?;
        Ok(Self {
            base_url,
            token,
            client,
        })
    }

    fn endpoint(&self, path: &str) -> String {
        format!("{}/v1/sync/{path}", self.base_url)
    }
}

impl SyncApi for SyncHttpClient {
    fn bootstrap(&mut self) -> Result<BootstrapResponse, SyncError> {
        let request = self
            .client
            .get(self.endpoint("bootstrap"))
            .bearer_auth(&self.token);
        decode(send(request)?, "bootstrap")
    }

    fn push(&mut self, request: &PushRequest) -> Result<PushResponse, SyncError> {
        if request.mutations.is_empty() {
            return Err(SyncError::Request(
                "a push needs at least one mutation".to_string(),
            ));
        }
        if request.mutations.len() > PUSH_BATCH as usize {
            return Err(SyncError::Request(format!(
                "a push carries at most {PUSH_BATCH} mutations, got {}",
                request.mutations.len()
            )));
        }
        let request = self
            .client
            .post(self.endpoint("push"))
            .bearer_auth(&self.token)
            .json(request);
        decode(send(request)?, "push")
    }

    fn pull(&mut self, since: i64, limit: u32) -> Result<PullResponse, SyncError> {
        let request = self
            .client
            .get(self.endpoint("pull"))
            .bearer_auth(&self.token)
            .query(&[("since", since), ("limit", i64::from(limit))]);
        decode(send(request)?, "pull")
    }
}

fn send(request: RequestBuilder) -> Result<Response, SyncError> {
    request.send().map_err(transport)
}

/// Formats a request failure without ever touching the request headers.
fn transport(error: reqwest::Error) -> SyncError {
    SyncError::Transport(bounded(&format!("the request failed: {error}")))
}

pub(crate) fn decode<T: DeserializeOwned>(
    response: Response,
    operation: &str,
) -> Result<T, SyncError> {
    let status = response.status();
    let body = response.text().map_err(|error| {
        SyncError::Transport(bounded(&format!(
            "cannot read the {operation} response: {error}"
        )))
    })?;
    if !status.is_success() {
        return Err(SyncError::Status {
            status: status.as_u16(),
            body: bounded(&body),
        });
    }
    serde_json::from_str(&body).map_err(|error| {
        SyncError::Decode(bounded(&format!(
            "the {operation} response is not valid JSON: {error}"
        )))
    })
}
