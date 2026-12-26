//! Local AI provider secret and transport tests (no sockets).

use std::collections::VecDeque;
use std::sync::Mutex;

use serde_json::{json, Value};

use crate::{
    chat_with_provider, probe_provider, AiChatError, AiChatRequest, AiHttpClient, AiHttpResponse,
    AiImage, AiMessage, AiSecretError, AiSecretStore, AiUsage, MemoryAiSecretStore,
    MAX_AI_SECRET_LENGTH,
};

#[derive(Debug, Clone)]
struct Captured {
    provider: String,
    url: String,
    headers: Vec<(String, String)>,
    body: Value,
}

struct FakeHttp {
    responses: Mutex<VecDeque<Result<AiHttpResponse, AiChatError>>>,
    requests: Mutex<Vec<Captured>>,
}

impl FakeHttp {
    fn new(responses: Vec<Result<AiHttpResponse, AiChatError>>) -> Self {
        Self {
            responses: Mutex::new(responses.into()),
            requests: Mutex::new(Vec::new()),
        }
    }

    fn take_requests(&self) -> Vec<Captured> {
        self.requests.lock().expect("requests lock").clone()
    }
}

impl AiHttpClient for FakeHttp {
    fn post_json(
        &self,
        provider: &str,
        url: &str,
        headers: Vec<(String, String)>,
        body: &Value,
    ) -> Result<AiHttpResponse, AiChatError> {
        self.requests.lock().expect("requests lock").push(Captured {
            provider: provider.to_string(),
            url: url.to_string(),
            headers,
            body: body.clone(),
        });
        self.responses
            .lock()
            .expect("responses lock")
            .pop_front()
            .unwrap_or_else(|| Err(AiChatError::Network("no fake response".to_string())))
    }
}

fn ok(body: Value) -> Result<AiHttpResponse, AiChatError> {
    Ok(AiHttpResponse {
        status: 200,
        body: body.to_string(),
    })
}

fn status(code: u16, body: &str) -> Result<AiHttpResponse, AiChatError> {
    Ok(AiHttpResponse {
        status: code,
        body: body.to_string(),
    })
}

fn request(provider: &str, model: &str) -> AiChatRequest {
    AiChatRequest {
        provider_id: "local-1".to_string(),
        provider: provider.to_string(),
        model: model.to_string(),
        base_url: None,
        messages: vec![
            AiMessage {
                role: "system".to_string(),
                content: "Be precise.".to_string(),
                images: Vec::new(),
            },
            AiMessage {
                role: "user".to_string(),
                content: "Hello".to_string(),
                images: Vec::new(),
            },
        ],
        max_tokens: Some(300),
        temperature: Some(0.2),
        response_schema: Some(json!({ "type": "object" })),
    }
}

fn secret_store() -> MemoryAiSecretStore {
    let store = MemoryAiSecretStore::new();
    store
        .save("local-1", "sk-secret-value")
        .expect("secret must save");
    store
}

#[test]
fn secret_store_roundtrips_and_never_falls_back_when_unavailable() {
    let store = MemoryAiSecretStore::new();
    assert_eq!(store.load("local-1").expect("load"), None);
    store
        .save("local-1", "  sk-secret  ")
        .expect("save must trim");
    assert!(store.has_secret("local-1"));
    assert_eq!(
        store.load("local-1").expect("load"),
        Some("sk-secret".to_string())
    );
    store.delete("local-1").expect("delete");
    assert_eq!(store.load("local-1").expect("load"), None);
    store.delete("local-1").expect("absent delete succeeds");

    let other = MemoryAiSecretStore::new();
    other
        .save("local-2", "sk-other")
        .expect("separate provider ids keep separate entries");
    assert_eq!(
        other.load("local-2").expect("load"),
        Some("sk-other".to_string())
    );

    let unavailable = MemoryAiSecretStore::unavailable();
    assert_eq!(
        unavailable.load("local-1"),
        Err(AiSecretError::Unavailable)
    );
    assert_eq!(
        unavailable.save("local-1", "sk"),
        Err(AiSecretError::Unavailable)
    );
    assert_eq!(
        unavailable.delete("local-1"),
        Err(AiSecretError::Unavailable)
    );
    assert!(!unavailable.has_secret("local-1"));
}

#[test]
fn secret_store_rejects_bad_ids_and_keys() {
    let store = MemoryAiSecretStore::new();
    for id in ["", "   ", "bad id", "bad/id", &"x".repeat(81)] {
        assert!(matches!(
            store.save(id, "sk"),
            Err(AiSecretError::Invalid(_))
        ));
    }
    for key in [
        "",
        "   ",
        "line\nbreak",
        &"k".repeat(MAX_AI_SECRET_LENGTH + 1),
    ] {
        assert!(matches!(
            store.save("local-1", key),
            Err(AiSecretError::Invalid(_))
        ));
    }
}

#[test]
fn openai_compatible_request_and_response_roundtrip() {
    let secrets = secret_store();
    let http = FakeHttp::new(vec![ok(json!({
        "model": "gpt-test",
        "choices": [{
            "message": { "content": "Hello back" },
            "finish_reason": "stop"
        }],
        "usage": {
            "prompt_tokens": 12,
            "completion_tokens": 4,
            "total_tokens": 16
        }
    }))]);
    let response =
        chat_with_provider(&secrets, &http, &request("openai", "gpt-test")).expect("answer");
    assert_eq!(response.text, "Hello back");
    assert_eq!(response.provider, "openai");
    assert_eq!(response.model, "gpt-test");
    assert_eq!(
        response.usage,
        AiUsage {
            input_tokens: 12,
            output_tokens: 4,
            total_tokens: 16
        }
    );
    assert_eq!(response.finish_reason.as_deref(), Some("stop"));

    let captured = http.take_requests();
    assert_eq!(captured.len(), 1);
    assert_eq!(captured[0].provider, "openai");
    assert_eq!(
        captured[0].url,
        "https://api.openai.com/v1/chat/completions"
    );
    assert!(captured[0]
        .headers
        .iter()
        .any(|(name, value)| name == "authorization" && value == "Bearer sk-secret-value"));
    assert_eq!(captured[0].body["model"], "gpt-test");
    assert_eq!(captured[0].body["messages"][0]["role"], "system");
    assert_eq!(captured[0].body["messages"][1]["content"], "Hello");
    assert_eq!(captured[0].body["max_tokens"], 300);
    assert_eq!(captured[0].body["temperature"], 0.2);
    assert_eq!(
        captured[0].body["response_format"]["type"],
        json!("json_schema")
    );
}

#[test]
fn opencode_sends_a_session_header_and_custom_base_url() {
    let secrets = secret_store();
    let http = FakeHttp::new(vec![ok(json!({
        "choices": [{ "message": { "content": "ok" } }],
        "usage": { "prompt_tokens": 1, "completion_tokens": 1 }
    }))]);
    let mut req = request("opencode", "deepseek-v4.1-flash");
    req.base_url = Some("https://gateway.example/v1/".to_string());
    chat_with_provider(&secrets, &http, &req).expect("answer");
    let captured = http.take_requests();
    assert_eq!(
        captured[0].url,
        "https://gateway.example/v1/chat/completions"
    );
    assert!(captured[0]
        .headers
        .iter()
        .any(|(name, value)| name == "x-opencode-session" && !value.is_empty()));
}

#[test]
fn anthropic_request_and_response_roundtrip_with_images() {
    let secrets = secret_store();
    let http = FakeHttp::new(vec![ok(json!({
        "model": "claude-test",
        "content": [{ "type": "text", "text": "Receipt" }],
        "usage": { "input_tokens": 20, "output_tokens": 5 },
        "stop_reason": "end_turn"
    }))]);
    let mut req = request("anthropic", "claude-test");
    req.messages[1].images.push(AiImage {
        media_type: "image/png".to_string(),
        data_base64: "AAAA".to_string(),
    });
    let response = chat_with_provider(&secrets, &http, &req).expect("answer");
    assert_eq!(response.text, "Receipt");
    assert_eq!(response.model, "claude-test");
    assert_eq!(response.usage.total_tokens, 25);
    let captured = http.take_requests();
    assert_eq!(captured[0].url, "https://api.anthropic.com/v1/messages");
    assert!(captured[0]
        .headers
        .iter()
        .any(|(name, value)| name == "x-api-key" && value == "sk-secret-value"));
    assert_eq!(captured[0].body["system"], "Be precise.");
    assert_eq!(captured[0].body["max_tokens"], 300);
    assert_eq!(captured[0].body["messages"][0]["role"], "user");
    assert_eq!(
        captured[0].body["messages"][0]["content"][0]["text"],
        "Hello"
    );
    assert_eq!(
        captured[0].body["messages"][0]["content"][1]["source"]["media_type"],
        "image/png"
    );
    assert_eq!(
        captured[0].body["messages"][0]["content"][1]["source"]["data"],
        "AAAA"
    );
}

#[test]
fn gemini_request_and_response_roundtrip() {
    let secrets = secret_store();
    let http = FakeHttp::new(vec![ok(json!({
        "candidates": [{
            "content": { "parts": [{ "text": "Hola" }] },
            "finishReason": "STOP"
        }],
        "usageMetadata": {
            "promptTokenCount": 9,
            "candidatesTokenCount": 2,
            "totalTokenCount": 11
        }
    }))]);
    let req = request("gemini", "gemini-2.5-flash");
    let response = chat_with_provider(&secrets, &http, &req).expect("answer");
    assert_eq!(response.text, "Hola");
    assert_eq!(response.usage.total_tokens, 11);
    let captured = http.take_requests();
    assert_eq!(
        captured[0].url,
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
    );
    assert!(captured[0]
        .headers
        .iter()
        .any(|(name, value)| name == "x-goog-api-key" && value == "sk-secret-value"));
    assert_eq!(
        captured[0].body["systemInstruction"]["parts"][0]["text"],
        "Be precise."
    );
    assert_eq!(captured[0].body["contents"][0]["role"], "user");
    assert_eq!(captured[0].body["generationConfig"]["maxOutputTokens"], 300);
}

#[test]
fn provider_errors_are_safe_and_never_echo_response_bodies() {
    let secrets = secret_store();
    for (code, expected) in [
        (401, "openai rejected the API key"),
        (403, "openai rejected the API key"),
        (429, "openai rate limit reached"),
        (503, "openai is unavailable"),
        (400, "openai rejected the request (HTTP 400)"),
    ] {
        let http = FakeHttp::new(vec![status(code, "body quoting sk-secret-value")]);
        let error = chat_with_provider(&secrets, &http, &request("openai", "gpt-test"))
            .expect_err("status must fail");
        assert_eq!(error.to_string(), expected);
        assert!(!error.to_string().contains("sk-secret-value"));
        assert!(!error.to_string().contains("body quoting"));
    }

    let http = FakeHttp::new(vec![Ok(AiHttpResponse {
        status: 200,
        body: "not json".to_string(),
    })]);
    let error = chat_with_provider(&secrets, &http, &request("openai", "gpt-test"))
        .expect_err("invalid json must fail");
    assert_eq!(error.to_string(), "openai returned non-JSON output.");

    let http = FakeHttp::new(vec![ok(json!({ "choices": [] }))]);
    let error = chat_with_provider(&secrets, &http, &request("openai", "gpt-test"))
        .expect_err("empty choices must fail");
    assert_eq!(error.to_string(), "openai returned no choices.");

    let http = FakeHttp::new(vec![Err(AiChatError::Network(
        "Could not reach openai.".to_string(),
    ))]);
    let error = chat_with_provider(&secrets, &http, &request("openai", "gpt-test"))
        .expect_err("network must fail");
    assert_eq!(error.to_string(), "Could not reach openai.");
}

#[test]
fn missing_secret_unknown_provider_and_pdf_attachments_are_typed() {
    let secrets = MemoryAiSecretStore::new();
    let http = FakeHttp::new(vec![]);
    assert_eq!(
        chat_with_provider(&secrets, &http, &request("openai", "gpt-test")),
        Err(AiChatError::MissingKey)
    );
    assert_eq!(
        chat_with_provider(&secrets, &http, &request("unknown", "model")),
        Err(AiChatError::InvalidRequest(
            "Unknown AI provider: unknown".to_string()
        ))
    );
    let mut req = request("openai", "gpt-test");
    req.messages[1].images.push(AiImage {
        media_type: "application/pdf".to_string(),
        data_base64: "AAAA".to_string(),
    });
    let error =
        chat_with_provider(&secret_store(), &http, &req).expect_err("pdf must be rejected");
    assert_eq!(
        error.to_string(),
        "Only JPEG, PNG or WebP images are supported locally."
    );
    assert!(!error.to_string().to_lowercase().contains("server"));
}

#[test]
fn mock_provider_is_deterministic_and_needs_no_secret() {
    let secrets = MemoryAiSecretStore::new();
    let http = FakeHttp::new(vec![]);
    let response = chat_with_provider(&secrets, &http, &request("mock", "mock"))
        .expect("mock must answer");
    assert_eq!(response.provider, "mock");
    assert!(response.text.contains("(mock) Hello"));
    assert!(http.take_requests().is_empty());
}

#[test]
fn probe_accepts_a_2xx_without_text_but_rejects_a_bad_key() {
    let secrets = secret_store();
    let http = FakeHttp::new(vec![ok(json!({ "choices": [] }))]);
    assert_eq!(
        probe_provider(&secrets, &http, "local-1", "openai", "gpt-test", None)
            .expect("probe must pass"),
        "gpt-test responded"
    );
    let captured = http.take_requests();
    assert_eq!(captured[0].body["max_tokens"], 1);

    let http = FakeHttp::new(vec![status(401, "bad key")]);
    let error = probe_provider(&secrets, &http, "local-1", "openai", "gpt-test", None)
        .expect_err("bad key must fail");
    assert_eq!(error.to_string(), "openai rejected the API key");
}
