//! The HTTP sync client against a raw `TcpListener` mock server.
//!
//! Each test runs one real request through the real blocking client. The mock
//! captures the bytes the client sent, so the path, the bearer header and the
//! JSON body are asserted exactly instead of through a stubbed transport.

use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use serde_json::json;

use crate::{PushMutation, PushRequest, SyncApi, SyncError, SyncHttpClient};

const TOKEN: &str = "test-token-0123456789";
const ACCOUNT_ID: &str = "0194f0a0-0000-7000-8000-000000000001";
const MUTATION_ID: &str = "0194f0a0-0000-7000-8000-000000000010";

struct MockServer {
    address: SocketAddr,
}

impl MockServer {
    /// Serves exactly one request with `status` and `body`.
    fn serve(status: &'static str, body: impl Into<String>) -> (Self, JoinHandle<Vec<u8>>) {
        let listener = TcpListener::bind("127.0.0.1:0").expect("the mock server must bind");
        let address = listener
            .local_addr()
            .expect("the mock server must have an address");
        listener
            .set_nonblocking(true)
            .expect("the listener must switch to nonblocking");
        let body = body.into();
        let handle = thread::spawn(move || {
            let mut stream = accept(&listener);
            let request = read_request(&mut stream);
            let response = format!(
                "HTTP/1.1 {status}\r\ncontent-type: application/json\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{body}",
                body.len()
            );
            stream
                .write_all(response.as_bytes())
                .expect("the response must be written");
            stream.flush().expect("the response must be flushed");
            request
        });
        (Self { address }, handle)
    }

    fn client(&self) -> SyncHttpClient {
        SyncHttpClient::new(format!("http://{}/", self.address), TOKEN)
            .expect("the client must build")
    }
}

/// Accepts one connection, or panics when the client never connects.
fn accept(listener: &TcpListener) -> TcpStream {
    let deadline = Instant::now() + Duration::from_secs(10);
    loop {
        match listener.accept() {
            Ok((stream, _)) => {
                // Windows accepted sockets inherit the listener's nonblocking mode.
                stream
                    .set_nonblocking(false)
                    .expect("the connection must switch to blocking");
                return stream;
            }
            Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                assert!(Instant::now() < deadline, "the client never connected");
                thread::sleep(Duration::from_millis(5));
            }
            Err(error) => panic!("the mock server cannot accept: {error}"),
        }
    }
}

fn read_request(stream: &mut TcpStream) -> Vec<u8> {
    stream
        .set_read_timeout(Some(Duration::from_secs(10)))
        .expect("the connection must accept a read timeout");
    let mut buffer = Vec::new();
    let mut chunk = [0_u8; 4096];
    loop {
        let Some(position) = find(&buffer, b"\r\n\r\n") else {
            let read = stream
                .read(&mut chunk)
                .expect("the request must be readable");
            if read == 0 {
                return buffer;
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
            let read = stream
                .read(&mut chunk)
                .expect("the request body must be readable");
            if read == 0 {
                break;
            }
            buffer.extend_from_slice(&chunk[..read]);
        }
        return buffer;
    }
}

fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack
        .windows(needle.len())
        .position(|window| window == needle)
}

fn request_text(handle: JoinHandle<Vec<u8>>) -> String {
    let bytes = handle.join().expect("the mock server thread must finish");
    String::from_utf8(bytes).expect("the captured request must be UTF-8")
}

#[test]
fn bootstrap_calls_the_sync_endpoint_with_a_bearer_token() {
    let (server, handle) = MockServer::serve(
        "200 OK",
        r#"{"accounts":[],"categories":[],"transactions":[],"subscriptions":[],"budgets":[],"goals":[],"fx_rates":[],"last_seq":7}"#,
    );
    let mut client = server.client();

    let response = client.bootstrap().expect("the bootstrap must succeed");
    assert_eq!(response.last_seq, 7);
    assert!(response.accounts.is_empty());

    let request = request_text(handle);
    assert!(
        request.starts_with("GET /v1/sync/bootstrap HTTP/1.1\r\n"),
        "unexpected request: {request}"
    );
    assert!(
        request
            .to_ascii_lowercase()
            .contains("authorization: bearer test-token-0123456789"),
        "missing the bearer header: {request}"
    );
}

#[test]
fn push_posts_the_mutations_as_json() {
    let (server, handle) = MockServer::serve(
        "200 OK",
        r#"{"applied":[{"mutation_id":"0194f0a0-0000-7000-8000-000000000010","entity_id":"0194f0a0-0000-7000-8000-000000000001","version":2,"seq":8,"duplicate":false}],"conflicts":[],"next_seq":8}"#,
    );
    let mut client = server.client();
    let push = PushRequest {
        device_id: None,
        mutations: vec![PushMutation {
            mutation_id: MUTATION_ID.to_string(),
            client_id: None,
            entity: "account".to_string(),
            entity_id: ACCOUNT_ID.to_string(),
            op: "update".to_string(),
            base_version: 1,
            payload: json!({ "name": "Renamed" }),
        }],
    };

    let response = client.push(&push).expect("the push must succeed");
    assert_eq!(response.applied.len(), 1);
    assert_eq!(response.applied[0].version, 2);

    let request = request_text(handle);
    assert!(
        request.starts_with("POST /v1/sync/push HTTP/1.1\r\n"),
        "unexpected request: {request}"
    );
    let lower = request.to_ascii_lowercase();
    assert!(
        lower.contains("content-type: application/json"),
        "missing the JSON content type: {request}"
    );
    assert!(
        lower.contains("authorization: bearer test-token-0123456789"),
        "missing the bearer header: {request}"
    );
    let body = format!(
        r#"{{"mutations":[{{"mutation_id":"{MUTATION_ID}","entity":"account","entity_id":"{ACCOUNT_ID}","op":"update","base_version":1,"payload":{{"name":"Renamed"}}}}]}}"#
    );
    assert!(request.contains(&body), "unexpected push body in {request}");
}

#[test]
fn pull_sends_the_cursor_and_reads_the_page() {
    let (server, handle) = MockServer::serve(
        "200 OK",
        r#"{"changes":[{"seq":6,"entity":"account","entity_id":"0194f0a0-0000-7000-8000-000000000001","op":"update","version":2,"payload":{"name":"A"},"deleted_at":null}],"next_seq":6,"has_more":true}"#,
    );
    let mut client = server.client();

    let response = client.pull(5, 200).expect("the pull must succeed");
    assert_eq!(response.changes.len(), 1);
    assert_eq!(response.changes[0].seq, 6);
    assert!(response.has_more);

    let request = request_text(handle);
    assert!(
        request.starts_with("GET /v1/sync/pull?since=5&limit=200 HTTP/1.1\r\n"),
        "unexpected request: {request}"
    );
}

#[test]
fn a_401_becomes_a_typed_error_without_the_token() {
    let (server, handle) = MockServer::serve(
        "401 Unauthorized",
        r#"{"detail":"the access token is not valid"}"#,
    );
    let mut client = server.client();

    let error = client
        .pull(0, 200)
        .expect_err("a 401 must fail the request");
    request_text(handle);

    match &error {
        SyncError::Status { status, body } => {
            assert_eq!(*status, 401);
            assert!(
                body.contains("the access token is not valid"),
                "unexpected body: {body}"
            );
        }
        other => panic!("unexpected error: {other}"),
    }
    let message = error.to_string();
    assert!(
        !message.contains(TOKEN),
        "the token must never surface: {message}"
    );
}

#[test]
fn a_malformed_body_becomes_a_decode_error() {
    let (server, handle) = MockServer::serve("200 OK", "not json at all");
    let mut client = server.client();

    let error = client
        .bootstrap()
        .expect_err("a malformed body must fail the request");
    request_text(handle);

    assert!(
        matches!(error, SyncError::Decode(_)),
        "unexpected error: {error}"
    );
}

#[test]
fn a_large_error_body_is_bounded_in_the_error() {
    let (server, handle) = MockServer::serve("500 Internal Server Error", "x".repeat(5_000));
    let mut client = server.client();

    let error = client.bootstrap().expect_err("a 500 must fail the request");
    request_text(handle);

    match &error {
        SyncError::Status { status, body } => {
            assert_eq!(*status, 500);
            assert!(
                body.chars().count() <= 200,
                "the snippet is not bounded: {} characters",
                body.chars().count()
            );
        }
        other => panic!("unexpected error: {other}"),
    }
}

#[test]
fn plaintext_http_is_rejected_for_non_loopback_hosts_and_allowed_for_loopback() {
    let rejected = SyncHttpClient::new("http://fin.example.test", TOKEN)
        .expect_err("a plaintext non-loopback host must be rejected");
    assert!(
        matches!(rejected, SyncError::Request(_)),
        "unexpected error: {rejected}"
    );
    assert!(
        !rejected.to_string().contains(TOKEN),
        "the error must not echo the token: {rejected}"
    );

    SyncHttpClient::new("http://127.0.0.1:8443", TOKEN)
        .expect("loopback plaintext must be allowed for local servers");
    SyncHttpClient::new("http://localhost:8443", TOKEN)
        .expect("localhost plaintext must be allowed for local servers");
    SyncHttpClient::new("https://fin.example.test", TOKEN)
        .expect("https must be allowed for any host");
}

#[test]
fn bootstrap_without_fx_rates_is_rejected() {
    let (server, _handle) = MockServer::serve(
        "200 OK",
        r#"{"accounts":[],"categories":[],"transactions":[],"subscriptions":[],"budgets":[],"goals":[],"last_seq":7}"#,
    );
    let mut client = server.client();

    let error = client
        .bootstrap()
        .expect_err("a bootstrap body without fx_rates must not decode");
    assert!(
        matches!(error, SyncError::Decode(_)),
        "unexpected error: {error}"
    );
}

#[test]
fn push_posts_an_fx_rate_mutation_with_its_payload() {
    let (server, handle) = MockServer::serve(
        "200 OK",
        r#"{"applied":[{"mutation_id":"0194f0a0-0000-7000-8000-000000000010","entity_id":"0194f0a0-0000-7000-8000-0000000000b1","version":1,"seq":8,"duplicate":false}],"conflicts":[],"next_seq":8}"#,
    );
    let mut client = server.client();
    let entity_id = "0194f0a0-0000-7000-8000-0000000000b1";
    let push = PushRequest {
        device_id: None,
        mutations: vec![PushMutation {
            mutation_id: MUTATION_ID.to_string(),
            client_id: None,
            entity: "fx_rate".to_string(),
            entity_id: entity_id.to_string(),
            op: "create".to_string(),
            base_version: 0,
            payload: json!({
                "from_currency": "EUR",
                "to_currency": "USD",
                "rate_date": "2026-12-01",
                "rate_micros": 1085000_i64
            }),
        }],
    };

    let response = client.push(&push).expect("the fx_rate push must succeed");
    assert_eq!(response.applied[0].version, 1);

    let request = request_text(handle);
    assert!(
        request.contains(r#""entity":"fx_rate""#),
        "the push must name the fx_rate entity: {request}"
    );
    assert!(
        request.contains(r#""rate_micros":1085000"#)
            && request.contains(r#""from_currency":"EUR""#)
            && request.contains(r#""rate_date":"2026-12-01""#),
        "the push must carry the fx_rate create payload: {request}"
    );
}

#[test]
fn bootstrap_without_the_entity_arrays_is_rejected() {
    let (server, _handle) = MockServer::serve("200 OK", "{}");
    let mut client = server.client();

    let error = client
        .bootstrap()
        .expect_err("an incomplete bootstrap body must not decode");
    assert!(
        matches!(error, SyncError::Decode(_)),
        "unexpected error: {error}"
    );
}

#[test]
fn the_client_rejects_a_bad_base_url_and_an_empty_token() {
    let bad_url = SyncHttpClient::new("ftp://fin.example.test", TOKEN)
        .expect_err("a non-HTTP scheme must be rejected");
    assert!(
        matches!(bad_url, SyncError::Request(_)),
        "unexpected error: {bad_url}"
    );

    let empty_token = SyncHttpClient::new("https://fin.example.test", "   ")
        .expect_err("an empty token must be rejected");
    assert!(
        matches!(empty_token, SyncError::Request(_)),
        "unexpected error: {empty_token}"
    );
}
