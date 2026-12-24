//! The connect HTTP client against a raw `TcpListener` mock server.

use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use crate::{snapshot_is_empty, BootstrapResponse, ConnectHttpClient, SyncError};

const PASSWORD: &str = "demo-password-123";
const ACCESS_TOKEN: &str = "access-token-0123456789";
const REFRESH_TOKEN: &str = "refresh-token-0123456789";

struct MockServer {
    address: SocketAddr,
}

impl MockServer {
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

    fn client(&self) -> ConnectHttpClient {
        ConnectHttpClient::new(format!("http://{}/", self.address)).expect("the client must build")
    }
}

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

const LOGIN_BODY: &str = r#"{"user":{"id":"0194f0a0-0000-7000-8000-0000000000aa","email":"demo@example.com","base_currency":"EUR","created_at":"2026-01-01T00:00:00Z"},"tokens":{"access_token":"access-token-0123456789","refresh_token":"refresh-token-0123456789","token_type":"bearer","expires_in":900}}"#;

#[test]
fn login_posts_the_credentials_and_reads_the_token_pair() {
    let (server, handle) = MockServer::serve("200 OK", LOGIN_BODY);
    let login = server
        .client()
        .login("demo@example.com", PASSWORD)
        .expect("the login must succeed");

    assert_eq!(login.user.email, "demo@example.com");
    assert_eq!(login.user.base_currency, "EUR");
    assert_eq!(login.tokens.access_token, ACCESS_TOKEN);
    assert_eq!(login.tokens.refresh_token, REFRESH_TOKEN);
    assert_eq!(login.tokens.token_type, "bearer");
    assert_eq!(login.tokens.expires_in, 900);

    let request = request_text(handle);
    assert!(
        request.starts_with("POST /v1/auth/login HTTP/1.1\r\n"),
        "unexpected request: {request}"
    );
    assert!(
        request
            .to_ascii_lowercase()
            .contains("content-type: application/json"),
        "the login must send JSON: {request}"
    );
    let body = request.split("\r\n\r\n").nth(1).unwrap_or_default();
    assert!(body.contains("\"email\":\"demo@example.com\""), "{body}");
    assert!(
        body.contains("\"password\":\"demo-password-123\""),
        "{body}"
    );
    assert!(body.contains("\"device_name\":\"Fin desktop\""), "{body}");
    assert!(body.contains("\"platform\":\"desktop\""), "{body}");
}

#[test]
fn the_login_token_debug_rendering_is_redacted() {
    let (server, handle) = MockServer::serve("200 OK", LOGIN_BODY);
    let login = server
        .client()
        .login("demo@example.com", PASSWORD)
        .expect("the login must succeed");
    handle.join().expect("the mock server thread must finish");

    let rendered = format!("{login:?}");
    assert!(
        !rendered.contains(ACCESS_TOKEN),
        "the access token leaked: {rendered}"
    );
    assert!(
        !rendered.contains(REFRESH_TOKEN),
        "the refresh token leaked: {rendered}"
    );
    assert!(
        rendered.contains("bearer"),
        "the debug keeps the harmless fields"
    );
}

#[test]
fn a_rejected_login_keeps_the_status_and_never_the_credentials() {
    let (server, handle) = MockServer::serve(
        "401 Unauthorized",
        r#"{"error":{"code":"invalid_credentials","message":"invalid email or password","details":{},"request_id":null}}"#,
    );
    let error = server
        .client()
        .login("demo@example.com", PASSWORD)
        .expect_err("a rejected login must fail");
    handle.join().expect("the mock server thread must finish");

    let rendered = error.to_string();
    assert!(rendered.contains("401"), "unexpected message: {rendered}");
    assert!(
        rendered.contains("invalid email or password"),
        "the server message must survive: {rendered}"
    );
    assert!(
        !rendered.contains(PASSWORD),
        "the password leaked: {rendered}"
    );
    assert!(
        !format!("{error:?}").contains(PASSWORD),
        "the password leaked in Debug output"
    );
    assert!(
        matches!(error, SyncError::Status { status: 401, .. }),
        "unexpected error: {error:?}"
    );
}

#[test]
fn the_login_client_rejects_missing_credentials_and_plain_http() {
    let client = ConnectHttpClient::new("https://fin.example.test").expect("https");
    for (email, password) in [("", PASSWORD), ("demo@example.com", "")] {
        let error = client
            .login(email, password)
            .expect_err("missing credentials must be rejected");
        assert!(matches!(error, SyncError::Request(_)), "{error:?}");
    }

    let error = ConnectHttpClient::new("http://fin.example.test")
        .expect_err("plain http outside loopback must be rejected");
    assert!(
        matches!(error, SyncError::Request(_)),
        "unexpected error: {error:?}"
    );
}

const REFRESH_BODY: &str = r#"{"access_token":"access-token-new-0123456789","refresh_token":"refresh-token-rotated-0123456789","token_type":"bearer","expires_in":900}"#;
const ME_BODY: &str = r#"{"id":"0194f0a0-0000-7000-8000-0000000000aa","email":"demo@example.com","base_currency":"EUR","created_at":"2026-01-01T00:00:00Z"}"#;

#[test]
fn refresh_posts_the_refresh_token_and_reads_the_rotated_pair() {
    let (server, handle) = MockServer::serve("200 OK", REFRESH_BODY);
    let tokens = server
        .client()
        .refresh(REFRESH_TOKEN)
        .expect("the refresh must succeed");

    assert_eq!(tokens.access_token, "access-token-new-0123456789");
    assert_eq!(tokens.refresh_token, "refresh-token-rotated-0123456789");
    assert_eq!(tokens.token_type, "bearer");
    assert_eq!(tokens.expires_in, 900);

    let request = request_text(handle);
    assert!(
        request.starts_with("POST /v1/auth/refresh HTTP/1.1\r\n"),
        "unexpected request: {request}"
    );
    let body = request.split("\r\n\r\n").nth(1).unwrap_or_default();
    assert!(
        body.contains(&format!("\"refresh_token\":\"{REFRESH_TOKEN}\"")),
        "the refresh token must travel in the JSON body: {body}"
    );
    assert!(
        !format!("{tokens:?}").contains(REFRESH_TOKEN),
        "the token pair debug rendering must stay redacted"
    );
}

#[test]
fn refresh_surfaces_a_401_status_without_reprinting_the_token() {
    let (server, handle) = MockServer::serve(
        "401 Unauthorized",
        r#"{"error":{"code":"unauthorized","message":"refresh token has been revoked","details":{},"request_id":null}}"#,
    );
    let error = server
        .client()
        .refresh(REFRESH_TOKEN)
        .expect_err("a revoked refresh token must fail");
    handle.join().expect("the mock server thread must finish");

    assert!(
        matches!(error, SyncError::Status { status: 401, .. }),
        "unexpected error: {error:?}"
    );
    assert!(!error.to_string().contains(REFRESH_TOKEN));
}

#[test]
fn me_reads_the_user_with_the_bearer_access_token() {
    let (server, handle) = MockServer::serve("200 OK", ME_BODY);
    let user = server
        .client()
        .me(ACCESS_TOKEN)
        .expect("the profile request must succeed");

    assert_eq!(user.id, "0194f0a0-0000-7000-8000-0000000000aa");
    assert_eq!(user.email, "demo@example.com");
    assert_eq!(user.base_currency, "EUR");
    assert_eq!(user.created_at, "2026-01-01T00:00:00Z");

    let request = request_text(handle);
    assert!(
        request.starts_with("GET /v1/me HTTP/1.1\r\n"),
        "unexpected request: {request}"
    );
    assert!(
        request.to_ascii_lowercase().contains(&format!(
            "authorization: bearer {}",
            ACCESS_TOKEN.to_ascii_lowercase()
        )),
        "the access token must travel as a bearer header: {request}"
    );
}

#[test]
fn only_a_completely_empty_bootstrap_counts_as_an_empty_server() {
    assert!(snapshot_is_empty(&BootstrapResponse::default()));

    let with_account = BootstrapResponse {
        accounts: vec![serde_json::json!({ "id": "0194f0a0-0000-7000-8000-000000000001" })],
        ..BootstrapResponse::default()
    };
    assert!(!snapshot_is_empty(&with_account));

    let with_goal = BootstrapResponse {
        goals: vec![serde_json::json!({ "id": "0194f0a0-0000-7000-8000-000000000002" })],
        ..BootstrapResponse::default()
    };
    assert!(!snapshot_is_empty(&with_goal));

    let with_fx_rate: BootstrapResponse = serde_json::from_value(serde_json::json!({
        "accounts": [],
        "categories": [],
        "transactions": [],
        "subscriptions": [],
        "budgets": [],
        "goals": [],
        "fx_rates": [{ "id": "0194f0a0-0000-7000-8000-000000000003" }],
        "last_seq": 0
    }))
    .expect("a complete bootstrap body must decode");
    assert!(
        !snapshot_is_empty(&with_fx_rate),
        "an fx rate makes the server non-empty too"
    );
}
