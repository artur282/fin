//! Local AI provider secrets and chat transport for a device-only profile.
//!
//! Provider API keys live only in the OS keyring under the `fin-desktop`
//! service with a per-provider account name. The keyring is opened per
//! operation, a missing or locked keyring is a typed error, and there is no
//! plaintext fallback. The key is never returned to the webview after saving,
//! never written to SQLite and never included in an error message.
//!
//! Chat requests are built here for the provider families Fin supports:
//! OpenAI-compatible endpoints (OpenAI, OpenRouter, Groq, DeepSeek, Mistral,
//! Together, OpenCode, Ollama, LM Studio), Anthropic Messages and Google
//! Gemini. The HTTP layer is behind [`AiHttpClient`] so tests drive every
//! provider without opening a socket.

use std::collections::HashMap;
use std::fmt;
use std::sync::Mutex;
use std::time::Duration;

use reqwest::blocking::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use uuid::Uuid;

/// The OS keyring service shared with the other desktop credentials.
pub const AI_KEYRING_SERVICE: &str = "fin-desktop";
/// The account prefix of a stored provider secret.
pub const AI_KEYRING_PREFIX: &str = "ai-provider:";
/// The typed message when the OS keyring cannot be accessed.
pub const AI_SECRET_UNAVAILABLE_MESSAGE: &str =
    "The OS keyring is unavailable; AI provider keys cannot be saved or read.";
/// The longest provider secret accepted from the page.
pub const MAX_AI_SECRET_LENGTH: usize = 4096;
const CHAT_TIMEOUT: Duration = Duration::from_secs(120);
const USER_AGENT: &str = "fin-desktop-ai";

/// Why a secret operation could not complete.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AiSecretError {
    /// The OS keyring is missing, locked or denied access.
    Unavailable,
    /// The provider id or secret is invalid.
    Invalid(String),
}

impl fmt::Display for AiSecretError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AiSecretError::Unavailable => write!(formatter, "{AI_SECRET_UNAVAILABLE_MESSAGE}"),
            AiSecretError::Invalid(message) => write!(formatter, "invalid AI provider key: {message}"),
        }
    }
}

impl std::error::Error for AiSecretError {}

/// The platform secret store used by local AI providers.
pub trait AiSecretStore: Send + Sync {
    fn save(&self, provider_id: &str, api_key: &str) -> Result<(), AiSecretError>;
    fn load(&self, provider_id: &str) -> Result<Option<String>, AiSecretError>;
    fn delete(&self, provider_id: &str) -> Result<(), AiSecretError>;
}

fn validate_provider_id(provider_id: &str) -> Result<(), AiSecretError> {
    let trimmed = provider_id.trim();
    if trimmed.is_empty() || trimmed.len() > 80 {
        return Err(AiSecretError::Invalid(
            "provider id must be 1-80 characters".to_string(),
        ));
    }
    if !trimmed
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_'))
    {
        return Err(AiSecretError::Invalid(
            "provider id may only use letters, digits, '-' and '_'".to_string(),
        ));
    }
    Ok(())
}

fn validate_api_key(api_key: &str) -> Result<&str, AiSecretError> {
    let trimmed = api_key.trim();
    if trimmed.is_empty() {
        return Err(AiSecretError::Invalid(
            "the API key must not be empty".to_string(),
        ));
    }
    if trimmed.len() > MAX_AI_SECRET_LENGTH || trimmed.contains('\n') || trimmed.contains('\r') {
        return Err(AiSecretError::Invalid(
            "the API key is too long or contains a line break".to_string(),
        ));
    }
    Ok(trimmed)
}

fn keyring_username(provider_id: &str) -> Result<String, AiSecretError> {
    validate_provider_id(provider_id)?;
    Ok(format!("{AI_KEYRING_PREFIX}{}", provider_id.trim()))
}

/// Runtime store backed by the OS keyring.
pub struct KeyringAiSecretStore {
    lock: Mutex<()>,
}

impl KeyringAiSecretStore {
    pub fn new() -> Self {
        Self {
            lock: Mutex::new(()),
        }
    }

    fn entry(&self, provider_id: &str) -> Result<keyring::Entry, AiSecretError> {
        let username = keyring_username(provider_id)?;
        keyring::Entry::new(AI_KEYRING_SERVICE, &username)
            .map_err(|_| AiSecretError::Unavailable)
    }
}

impl Default for KeyringAiSecretStore {
    fn default() -> Self {
        Self::new()
    }
}

impl AiSecretStore for KeyringAiSecretStore {
    fn save(&self, provider_id: &str, api_key: &str) -> Result<(), AiSecretError> {
        let secret = validate_api_key(api_key)?;
        let _guard = self
            .lock
            .lock()
            .map_err(|_| AiSecretError::Unavailable)?;
        let entry = self.entry(provider_id)?;
        entry
            .set_password(secret)
            .map_err(|_| AiSecretError::Unavailable)
    }

    fn load(&self, provider_id: &str) -> Result<Option<String>, AiSecretError> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| AiSecretError::Unavailable)?;
        let entry = self.entry(provider_id)?;
        match entry.get_password() {
            Ok(secret) => Ok(Some(secret)),
            Err(keyring::Error::NoEntry) => Ok(None),
            Err(_) => Err(AiSecretError::Unavailable),
        }
    }

    fn delete(&self, provider_id: &str) -> Result<(), AiSecretError> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| AiSecretError::Unavailable)?;
        let entry = self.entry(provider_id)?;
        match entry.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
            Err(_) => Err(AiSecretError::Unavailable),
        }
    }
}

struct MemorySecretState {
    unavailable: bool,
    secrets: HashMap<String, String>,
}

/// In-memory fake used by tests and by explicit wiring.
pub struct MemoryAiSecretStore {
    lock: Mutex<MemorySecretState>,
}

impl MemoryAiSecretStore {
    pub fn new() -> Self {
        Self {
            lock: Mutex::new(MemorySecretState {
                unavailable: false,
                secrets: HashMap::new(),
            }),
        }
    }

    pub fn unavailable() -> Self {
        Self {
            lock: Mutex::new(MemorySecretState {
                unavailable: true,
                secrets: HashMap::new(),
            }),
        }
    }

    pub fn set_unavailable(&self, unavailable: bool) {
        if let Ok(mut state) = self.lock.lock() {
            state.unavailable = unavailable;
        }
    }

    pub fn has_secret(&self, provider_id: &str) -> bool {
        match self.lock.lock() {
            Ok(state) => state.secrets.contains_key(provider_id),
            Err(_) => false,
        }
    }
}

impl Default for MemoryAiSecretStore {
    fn default() -> Self {
        Self::new()
    }
}

impl AiSecretStore for MemoryAiSecretStore {
    fn save(&self, provider_id: &str, api_key: &str) -> Result<(), AiSecretError> {
        let secret = validate_api_key(api_key)?;
        validate_provider_id(provider_id)?;
        let mut state = self.lock.lock().map_err(|_| AiSecretError::Unavailable)?;
        if state.unavailable {
            return Err(AiSecretError::Unavailable);
        }
        state
            .secrets
            .insert(provider_id.trim().to_string(), secret.to_string());
        Ok(())
    }

    fn load(&self, provider_id: &str) -> Result<Option<String>, AiSecretError> {
        validate_provider_id(provider_id)?;
        let state = self.lock.lock().map_err(|_| AiSecretError::Unavailable)?;
        if state.unavailable {
            return Err(AiSecretError::Unavailable);
        }
        Ok(state.secrets.get(provider_id.trim()).cloned())
    }

    fn delete(&self, provider_id: &str) -> Result<(), AiSecretError> {
        validate_provider_id(provider_id)?;
        let mut state = self.lock.lock().map_err(|_| AiSecretError::Unavailable)?;
        if state.unavailable {
            return Err(AiSecretError::Unavailable);
        }
        state.secrets.remove(provider_id.trim());
        Ok(())
    }
}

// --- chat requests --------------------------------------------------------

/// One image attached to a chat message.
#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
pub struct AiImage {
    pub media_type: String,
    pub data_base64: String,
}

/// One chat message in the OpenAI-style role vocabulary.
#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
pub struct AiMessage {
    pub role: String,
    pub content: String,
    #[serde(default)]
    pub images: Vec<AiImage>,
}

/// A provider chat request sent from the local web app.
#[derive(Debug, Clone, Deserialize)]
pub struct AiChatRequest {
    pub provider_id: String,
    pub provider: String,
    pub model: String,
    #[serde(default)]
    pub base_url: Option<String>,
    pub messages: Vec<AiMessage>,
    #[serde(default)]
    pub max_tokens: Option<u32>,
    #[serde(default)]
    pub temperature: Option<f64>,
    #[serde(default)]
    pub response_schema: Option<Value>,
}

/// Token usage returned to the page.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize)]
pub struct AiUsage {
    pub input_tokens: i64,
    pub output_tokens: i64,
    pub total_tokens: i64,
}

/// The provider answer, safe to return to the page.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct AiChatResponse {
    pub provider: String,
    pub model: String,
    pub text: String,
    pub usage: AiUsage,
    pub finish_reason: Option<String>,
}

/// The HTTP response captured by [`AiHttpClient`].
#[derive(Debug, Clone)]
pub struct AiHttpResponse {
    pub status: u16,
    pub body: String,
}

/// The transport seam so provider tests never need a socket.
pub trait AiHttpClient: Send + Sync {
    fn post_json(
        &self,
        provider: &str,
        url: &str,
        headers: Vec<(String, String)>,
        body: &Value,
    ) -> Result<AiHttpResponse, AiChatError>;
}

/// Why a provider chat request could not complete. Messages are safe to show.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AiChatError {
    InvalidRequest(String),
    MissingKey,
    KeyUnavailable(String),
    Network(String),
    RejectedKey(String),
    RateLimited(String),
    Unavailable(String),
    Rejected(String),
    InvalidResponse(String),
}

impl fmt::Display for AiChatError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AiChatError::InvalidRequest(message) => write!(formatter, "{message}"),
            AiChatError::MissingKey => write!(
                formatter,
                "This AI provider has no API key stored on this device."
            ),
            AiChatError::KeyUnavailable(message) => write!(formatter, "{message}"),
            AiChatError::Network(message) => write!(formatter, "{message}"),
            AiChatError::RejectedKey(provider) => {
                write!(formatter, "{provider} rejected the API key")
            }
            AiChatError::RateLimited(provider) => {
                write!(formatter, "{provider} rate limit reached")
            }
            AiChatError::Unavailable(provider) => write!(formatter, "{provider} is unavailable"),
            AiChatError::Rejected(message) => write!(formatter, "{message}"),
            AiChatError::InvalidResponse(message) => write!(formatter, "{message}"),
        }
    }
}

impl std::error::Error for AiChatError {}

/// The real blocking HTTP transport used by the desktop shell.
pub struct ReqwestAiHttpClient;

impl ReqwestAiHttpClient {
    pub fn new() -> Self {
        Self
    }
}

impl Default for ReqwestAiHttpClient {
    fn default() -> Self {
        Self::new()
    }
}

impl AiHttpClient for ReqwestAiHttpClient {
    fn post_json(
        &self,
        provider: &str,
        url: &str,
        headers: Vec<(String, String)>,
        body: &Value,
    ) -> Result<AiHttpResponse, AiChatError> {
        let client = Client::builder()
            .user_agent(USER_AGENT)
            .timeout(CHAT_TIMEOUT)
            .build()
            .map_err(|_| AiChatError::Network(format!("Could not reach {provider}.")))?;
        let mut request = client.post(url).json(body);
        for (name, value) in headers {
            request = request.header(name, value);
        }
        let response = request
            .send()
            .map_err(|_| AiChatError::Network(format!("Could not reach {provider}.")))?;
        let status = response.status().as_u16();
        let body = response
            .text()
            .map_err(|_| AiChatError::InvalidResponse(format!("{provider} returned an invalid answer.")))?;
        Ok(AiHttpResponse { status, body })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ProviderKind {
    OpenAiCompatible,
    Anthropic,
    Gemini,
    Mock,
}

struct ProviderSpec {
    kind: ProviderKind,
    base_url: &'static str,
}

fn provider_spec(provider: &str) -> Option<ProviderSpec> {
    let spec = match provider {
        "mock" => ProviderSpec {
            kind: ProviderKind::Mock,
            base_url: "",
        },
        "openai" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://api.openai.com/v1",
        },
        "anthropic" => ProviderSpec {
            kind: ProviderKind::Anthropic,
            base_url: "https://api.anthropic.com",
        },
        "gemini" => ProviderSpec {
            kind: ProviderKind::Gemini,
            base_url: "https://generativelanguage.googleapis.com",
        },
        "openrouter" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://openrouter.ai/api/v1",
        },
        "groq" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://api.groq.com/openai/v1",
        },
        "deepseek" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://api.deepseek.com/v1",
        },
        "mistral" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://api.mistral.ai/v1",
        },
        "together" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://api.together.xyz/v1",
        },
        "opencode" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "https://opencode.ai/zen/go/v1",
        },
        "ollama" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "http://127.0.0.1:11434/v1",
        },
        "lmstudio" => ProviderSpec {
            kind: ProviderKind::OpenAiCompatible,
            base_url: "http://127.0.0.1:1234/v1",
        },
        _ => return None,
    };
    Some(spec)
}

fn normalize_request(request: &AiChatRequest) -> Result<(ProviderSpec, String), AiChatError> {
    if request.messages.is_empty() {
        return Err(AiChatError::InvalidRequest(
            "A chat request needs at least one message.".to_string(),
        ));
    }
    let model = request.model.trim();
    if model.is_empty() {
        return Err(AiChatError::InvalidRequest(
            "Model is required.".to_string(),
        ));
    }
    let provider = request.provider.trim();
    let spec = provider_spec(provider)
        .ok_or_else(|| AiChatError::InvalidRequest(format!("Unknown AI provider: {provider}")))?;
    for message in &request.messages {
        if !matches!(message.role.as_str(), "system" | "user" | "assistant") {
            return Err(AiChatError::InvalidRequest(format!(
                "Unsupported message role: {}",
                message.role
            )));
        }
        for image in &message.images {
            if !matches!(
                image.media_type.as_str(),
                "image/jpeg" | "image/png" | "image/webp"
            ) {
                return Err(AiChatError::InvalidRequest(
                    "Only JPEG, PNG or WebP images are supported locally.".to_string(),
                ));
            }
            if image.data_base64.trim().is_empty() {
                return Err(AiChatError::InvalidRequest(
                    "An image attachment is empty.".to_string(),
                ));
            }
        }
    }
    let base_url = match request.base_url.as_deref().map(str::trim) {
        Some(value) if !value.is_empty() => value.trim_end_matches('/').to_string(),
        _ => spec.base_url.to_string(),
    };
    if spec.kind != ProviderKind::Mock {
        let parsed = reqwest::Url::parse(&base_url).map_err(|_| {
            AiChatError::InvalidRequest("Base URL must start with http:// or https://.".to_string())
        })?;
        if !matches!(parsed.scheme(), "http" | "https") {
            return Err(AiChatError::InvalidRequest(
                "Base URL must start with http:// or https://.".to_string(),
            ));
        }
    }
    Ok((spec, base_url))
}

fn openai_messages(messages: &[AiMessage]) -> Vec<Value> {
    messages
        .iter()
        .map(|message| {
            if message.images.is_empty() {
                json!({ "role": message.role, "content": message.content })
            } else {
                let mut content = Vec::new();
                if !message.content.is_empty() {
                    content.push(json!({ "type": "text", "text": message.content }));
                }
                for image in &message.images {
                    content.push(json!({
                        "type": "image_url",
                        "image_url": {
                            "url": format!("data:{};base64,{}", image.media_type, image.data_base64)
                        }
                    }));
                }
                json!({ "role": message.role, "content": content })
            }
        })
        .collect()
}

fn build_openai_request(
    request: &AiChatRequest,
    base_url: &str,
    secret: &str,
) -> (String, Vec<(String, String)>, Value) {
    let mut body = json!({
        "model": request.model.trim(),
        "messages": openai_messages(&request.messages),
    });
    if let Some(max_tokens) = request.max_tokens {
        body["max_tokens"] = json!(max_tokens);
    }
    if let Some(temperature) = request.temperature {
        body["temperature"] = json!(temperature);
    }
    if let Some(schema) = &request.response_schema {
        body["response_format"] = json!({
            "type": "json_schema",
            "json_schema": { "name": "response", "schema": schema }
        });
    }
    let mut headers = vec![
        ("content-type".to_string(), "application/json".to_string()),
        ("authorization".to_string(), format!("Bearer {secret}")),
    ];
    if request.provider.trim() == "opencode" {
        headers.push((
            "x-opencode-session".to_string(),
            Uuid::now_v7().to_string(),
        ));
    }
    (format!("{base_url}/chat/completions"), headers, body)
}

fn build_anthropic_request(
    request: &AiChatRequest,
    base_url: &str,
    secret: &str,
) -> (String, Vec<(String, String)>, Value) {
    let system_parts: Vec<&str> = request
        .messages
        .iter()
        .filter(|message| message.role == "system")
        .map(|message| message.content.as_str())
        .collect();
    let conversation: Vec<Value> = request
        .messages
        .iter()
        .filter(|message| message.role != "system")
        .map(|message| {
            let role = if message.role == "assistant" {
                "assistant"
            } else {
                "user"
            };
            let content = if message.images.is_empty() {
                json!(message.content)
            } else {
                let mut blocks = Vec::new();
                if !message.content.is_empty() {
                    blocks.push(json!({ "type": "text", "text": message.content }));
                }
                for image in &message.images {
                    blocks.push(json!({
                        "type": "image",
                        "source": {
                            "type": "base64",
                            "media_type": image.media_type,
                            "data": image.data_base64
                        }
                    }));
                }
                Value::Array(blocks)
            };
            json!({ "role": role, "content": content })
        })
        .collect();
    let mut body = json!({
        "model": request.model.trim(),
        "max_tokens": request.max_tokens.unwrap_or(1024),
        "messages": conversation,
    });
    if !system_parts.is_empty() {
        body["system"] = json!(system_parts.join("\n\n"));
    }
    if let Some(temperature) = request.temperature {
        body["temperature"] = json!(temperature);
    }
    let headers = vec![
        ("content-type".to_string(), "application/json".to_string()),
        ("anthropic-version".to_string(), "2023-06-01".to_string()),
        ("x-api-key".to_string(), secret.to_string()),
    ];
    (format!("{base_url}/v1/messages"), headers, body)
}

fn build_gemini_request(
    request: &AiChatRequest,
    base_url: &str,
    secret: &str,
) -> (String, Vec<(String, String)>, Value) {
    let system_parts: Vec<&str> = request
        .messages
        .iter()
        .filter(|message| message.role == "system")
        .map(|message| message.content.as_str())
        .collect();
    let contents: Vec<Value> = request
        .messages
        .iter()
        .filter(|message| message.role != "system")
        .map(|message| {
            let role = if message.role == "assistant" {
                "model"
            } else {
                "user"
            };
            let mut parts = Vec::new();
            if !message.content.is_empty() {
                parts.push(json!({ "text": message.content }));
            }
            for image in &message.images {
                parts.push(json!({
                    "inlineData": {
                        "mimeType": image.media_type,
                        "data": image.data_base64
                    }
                }));
            }
            if parts.is_empty() {
                parts.push(json!({ "text": message.content }));
            }
            json!({ "role": role, "parts": parts })
        })
        .collect();
    let mut body = json!({ "contents": contents });
    if !system_parts.is_empty() {
        body["systemInstruction"] = json!({
            "parts": [{ "text": system_parts.join("\n\n") }]
        });
    }
    let mut generation = serde_json::Map::new();
    if let Some(temperature) = request.temperature {
        generation.insert("temperature".to_string(), json!(temperature));
    }
    if let Some(max_tokens) = request.max_tokens {
        generation.insert("maxOutputTokens".to_string(), json!(max_tokens));
    }
    if !generation.is_empty() {
        body["generationConfig"] = Value::Object(generation);
    }
    let model = request.model.trim();
    let encoded: String = url_escape(model);
    let headers = vec![
        ("content-type".to_string(), "application/json".to_string()),
        ("x-goog-api-key".to_string(), secret.to_string()),
    ];
    (
        format!("{base_url}/v1beta/models/{encoded}:generateContent"),
        headers,
        body,
    )
}

fn url_escape(value: &str) -> String {
    let mut encoded = String::new();
    for byte in value.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                encoded.push(byte as char)
            }
            _ => encoded.push_str(&format!("%{byte:02X}")),
        }
    }
    encoded
}

fn parse_json_body(provider: &str, response: &AiHttpResponse) -> Result<Value, AiChatError> {
    if !(200..300).contains(&response.status) {
        return Err(map_status(provider, response.status));
    }
    serde_json::from_str(&response.body).map_err(|_| {
        AiChatError::InvalidResponse(format!("{provider} returned non-JSON output."))
    })
}

fn map_status(provider: &str, status: u16) -> AiChatError {
    match status {
        401 | 403 => AiChatError::RejectedKey(provider.to_string()),
        429 => AiChatError::RateLimited(provider.to_string()),
        500..=599 => AiChatError::Unavailable(provider.to_string()),
        _ => AiChatError::Rejected(format!(
            "{provider} rejected the request (HTTP {status})"
        )),
    }
}

fn int_field(value: Option<&Value>) -> i64 {
    value
        .and_then(Value::as_i64)
        .or_else(|| value.and_then(Value::as_f64).map(|number| number as i64))
        .unwrap_or(0)
        .max(0)
}

fn parse_openai_response(
    provider: &str,
    request: &AiChatRequest,
    data: &Value,
) -> Result<AiChatResponse, AiChatError> {
    let choices = data.get("choices").and_then(Value::as_array);
    let choice = choices
        .and_then(|items| items.first())
        .and_then(Value::as_object)
        .ok_or_else(|| AiChatError::InvalidResponse(format!("{provider} returned no choices.")))?;
    let message = choice
        .get("message")
        .and_then(Value::as_object)
        .ok_or_else(|| AiChatError::InvalidResponse(format!("{provider} returned no message.")))?;
    let text = match message.get("content") {
        Some(Value::String(text)) => text.clone(),
        Some(Value::Array(parts)) => {
            let joined: String = parts
                .iter()
                .filter_map(|part| part.get("text").and_then(Value::as_str))
                .collect();
            joined
        }
        _ => String::new(),
    };
    if text.is_empty() {
        return Err(AiChatError::InvalidResponse(format!(
            "{provider} returned an empty or malformed message."
        )));
    }
    let usage = data.get("usage");
    let input_tokens = int_field(usage.and_then(|value| value.get("prompt_tokens")));
    let output_tokens = int_field(usage.and_then(|value| value.get("completion_tokens")));
    let total_tokens = {
        let reported = int_field(usage.and_then(|value| value.get("total_tokens")));
        if reported > 0 {
            reported
        } else {
            input_tokens + output_tokens
        }
    };
    Ok(AiChatResponse {
        provider: provider.to_string(),
        model: data
            .get("model")
            .and_then(Value::as_str)
            .unwrap_or_else(|| request.model.trim())
            .to_string(),
        text,
        usage: AiUsage {
            input_tokens,
            output_tokens,
            total_tokens,
        },
        finish_reason: choice
            .get("finish_reason")
            .and_then(Value::as_str)
            .map(str::to_string),
    })
}

fn parse_anthropic_response(
    provider: &str,
    request: &AiChatRequest,
    data: &Value,
) -> Result<AiChatResponse, AiChatError> {
    let blocks = data.get("content").and_then(Value::as_array);
    let text: String = blocks
        .map(|items| {
            items
                .iter()
                .filter(|block| block.get("type").and_then(Value::as_str) == Some("text"))
                .filter_map(|block| block.get("text").and_then(Value::as_str))
                .collect()
        })
        .unwrap_or_default();
    if text.is_empty() {
        return Err(AiChatError::InvalidResponse(format!(
            "{provider} returned no text."
        )));
    }
    let usage = data.get("usage");
    let input_tokens = int_field(usage.and_then(|value| value.get("input_tokens")));
    let output_tokens = int_field(usage.and_then(|value| value.get("output_tokens")));
    Ok(AiChatResponse {
        provider: provider.to_string(),
        model: data
            .get("model")
            .and_then(Value::as_str)
            .unwrap_or_else(|| request.model.trim())
            .to_string(),
        text,
        usage: AiUsage {
            input_tokens,
            output_tokens,
            total_tokens: input_tokens + output_tokens,
        },
        finish_reason: data
            .get("stop_reason")
            .and_then(Value::as_str)
            .map(str::to_string),
    })
}

fn parse_gemini_response(
    provider: &str,
    request: &AiChatRequest,
    data: &Value,
) -> Result<AiChatResponse, AiChatError> {
    let candidate = data
        .get("candidates")
        .and_then(Value::as_array)
        .and_then(|items| items.first())
        .and_then(Value::as_object)
        .ok_or_else(|| AiChatError::InvalidResponse(format!("{provider} returned no candidates.")))?;
    let text: String = candidate
        .get("content")
        .and_then(|content| content.get("parts"))
        .and_then(Value::as_array)
        .map(|parts| {
            parts
                .iter()
                .filter_map(|part| part.get("text").and_then(Value::as_str))
                .collect()
        })
        .unwrap_or_default();
    if text.is_empty() {
        return Err(AiChatError::InvalidResponse(format!(
            "{provider} returned no text."
        )));
    }
    let usage = data.get("usageMetadata");
    let input_tokens = int_field(usage.and_then(|value| value.get("promptTokenCount")));
    let output_tokens = int_field(usage.and_then(|value| value.get("candidatesTokenCount")));
    let reported = int_field(usage.and_then(|value| value.get("totalTokenCount")));
    Ok(AiChatResponse {
        provider: provider.to_string(),
        model: request.model.trim().to_string(),
        text,
        usage: AiUsage {
            input_tokens,
            output_tokens,
            total_tokens: if reported > 0 {
                reported
            } else {
                input_tokens + output_tokens
            },
        },
        finish_reason: candidate
            .get("finishReason")
            .and_then(Value::as_str)
            .map(str::to_string),
    })
}

fn mock_response(request: &AiChatRequest) -> Result<AiChatResponse, AiChatError> {
    let question = request
        .messages
        .iter()
        .rev()
        .find(|message| message.role == "user")
        .map(|message| message.content.as_str())
        .unwrap_or("ping");
    let text = json!({
        "answer": format!("(mock) {}", question.chars().take(200).collect::<String>()),
        "insufficient_data": false,
        "citations": { "transaction_ids": [], "aggregate_ids": [] }
    })
    .to_string();
    Ok(AiChatResponse {
        provider: "mock".to_string(),
        model: request.model.trim().to_string(),
        text,
        usage: AiUsage {
            input_tokens: question.split_whitespace().count() as i64,
            output_tokens: 3,
            total_tokens: question.split_whitespace().count() as i64 + 3,
        },
        finish_reason: Some("stop".to_string()),
    })
}

/// Runs one provider chat request using `secrets` and `http`.
pub fn chat_with_provider(
    secrets: &dyn AiSecretStore,
    http: &dyn AiHttpClient,
    request: &AiChatRequest,
) -> Result<AiChatResponse, AiChatError> {
    let (spec, base_url) = normalize_request(request)?;
    if spec.kind == ProviderKind::Mock {
        return mock_response(request);
    }
    let secret = secrets
        .load(&request.provider_id)
        .map_err(|error| match error {
            AiSecretError::Unavailable => {
                AiChatError::KeyUnavailable(AI_SECRET_UNAVAILABLE_MESSAGE.to_string())
            }
            AiSecretError::Invalid(message) => AiChatError::InvalidRequest(message),
        })?
        .ok_or(AiChatError::MissingKey)?;
    let provider = request.provider.trim();
    let (url, headers, body) = match spec.kind {
        ProviderKind::OpenAiCompatible => build_openai_request(request, &base_url, &secret),
        ProviderKind::Anthropic => build_anthropic_request(request, &base_url, &secret),
        ProviderKind::Gemini => build_gemini_request(request, &base_url, &secret),
        ProviderKind::Mock => unreachable!("mock returned above"),
    };
    let response = http.post_json(provider, &url, headers, &body)?;
    let data = parse_json_body(provider, &response)?;
    match spec.kind {
        ProviderKind::OpenAiCompatible => parse_openai_response(provider, request, &data),
        ProviderKind::Anthropic => parse_anthropic_response(provider, request, &data),
        ProviderKind::Gemini => parse_gemini_response(provider, request, &data),
        ProviderKind::Mock => unreachable!("mock returned above"),
    }
}

/// Minimal one-token chat proving reachability and key validity.
pub fn probe_provider(
    secrets: &dyn AiSecretStore,
    http: &dyn AiHttpClient,
    provider_id: &str,
    provider: &str,
    model: &str,
    base_url: Option<&str>,
) -> Result<String, AiChatError> {
    let request = AiChatRequest {
        provider_id: provider_id.to_string(),
        provider: provider.to_string(),
        model: model.to_string(),
        base_url: base_url.map(str::to_string),
        messages: vec![AiMessage {
            role: "user".to_string(),
            content: "ping".to_string(),
            images: Vec::new(),
        }],
        max_tokens: Some(1),
        temperature: Some(0.0),
        response_schema: None,
    };
    match chat_with_provider(secrets, http, &request) {
        Ok(_) => Ok(format!("{model} responded")),
        // A 2xx response with no text (reasoning models) already proved the
        // endpoint and key; only malformed non-2xx/network cases fail.
        Err(AiChatError::InvalidResponse(_)) if provider != "mock" => {
            Ok(format!("{model} responded"))
        }
        Err(error) => Err(error),
    }
}

