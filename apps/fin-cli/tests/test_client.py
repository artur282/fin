from __future__ import annotations

import json
from typing import Any

import httpx
import pytest
from py_core.keyring import MemorySecretStore

from fin_cli.auth import AuthSession
from fin_cli.client import ApiClient, ApiError


def _auth_response(access: str, refresh: str, expires_in: int = 900) -> dict[str, Any]:
    return {
        "user": {"id": "u1", "email": "demo@example.com", "base_currency": "EUR"},
        "tokens": {
            "access_token": access,
            "refresh_token": refresh,
            "token_type": "bearer",
            "expires_in": expires_in,
        },
    }


def _client(handler: httpx.MockTransport, store: MemorySecretStore | None = None) -> ApiClient:
    return ApiClient(
        "http://fin.test",
        AuthSession(store or MemorySecretStore()),
        transport=handler,
    )


def test_login_stores_tokens_and_refresh_rotates() -> None:
    calls: list[str] = []
    store = MemorySecretStore()

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(request.url.path)
        if request.url.path == "/v1/auth/login":
            return httpx.Response(200, json=_auth_response("access-1", "refresh-1"))
        if request.url.path == "/v1/auth/refresh":
            body = json.loads(request.content)
            assert body == {"refresh_token": "refresh-1"}
            return httpx.Response(200, json=_auth_response("access-2", "refresh-2"))
        if request.url.path == "/v1/accounts":
            assert request.headers["Authorization"] == "Bearer access-2"
            return httpx.Response(200, json=[])
        return httpx.Response(404, json={"error": {"code": "not_found", "message": "no"}})

    client = _client(httpx.MockTransport(handler), store)
    client.login(email="demo@example.com", password="secret")
    # Force the cached access token to look expired; the next call refreshes.
    store.set("access_expires_at", "0")
    assert client.request("GET", "/v1/accounts") == []
    assert calls == ["/v1/auth/login", "/v1/auth/refresh", "/v1/accounts"]
    assert store.get("refresh_token") == "refresh-2"
    assert store.get("api_url") == "http://fin.test"


def test_401_refreshes_once_and_retries() -> None:
    calls: list[str] = []
    store = MemorySecretStore(
        {"access_token": "stale", "access_expires_at": "9999999999", "refresh_token": "r1"}
    )
    attempts = {"accounts": 0}

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(request.url.path)
        if request.url.path == "/v1/auth/refresh":
            return httpx.Response(200, json=_auth_response("fresh", "r2"))
        if request.url.path == "/v1/accounts":
            attempts["accounts"] += 1
            if attempts["accounts"] == 1:
                return httpx.Response(
                    401,
                    json={"error": {"code": "unauthorized", "message": "expired"}},
                )
            return httpx.Response(200, json=[{"id": "a1"}])
        return httpx.Response(500)

    client = _client(httpx.MockTransport(handler), store)
    assert client.request("GET", "/v1/accounts") == [{"id": "a1"}]
    assert calls == ["/v1/accounts", "/v1/auth/refresh", "/v1/accounts"]
    assert store.get("refresh_token") == "r2"


def test_api_error_maps_envelope_and_exit_code() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            422,
            json={
                "error": {
                    "code": "invalid_input",
                    "message": "bad month",
                    "details": {"month": "x"},
                    "request_id": "rid-1",
                }
            },
        )

    client = _client(
        httpx.MockTransport(handler),
        MemorySecretStore({"access_token": "a", "access_expires_at": "9999999999"}),
    )
    with pytest.raises(ApiError) as caught:
        client.request("GET", "/v1/reports/monthly")
    error = caught.value
    assert (error.status, error.code, error.message) == (422, "invalid_input", "bad month")
    assert error.details == {"month": "x"}
    assert error.request_id == "rid-1"
    assert error.exit_code == 2


@pytest.mark.parametrize(
    ("status", "expected"),
    [(400, 2), (409, 4), (401, 5), (500, 5), (404, 5)],
)
def test_exit_code_by_status(status: int, expected: int) -> None:
    error = ApiError(status, "code", "message")
    assert error.exit_code == expected


def test_logout_clears_tokens_even_when_the_call_fails() -> None:
    store = MemorySecretStore(
        {"access_token": "a", "access_expires_at": "9999999999", "refresh_token": "r"}
    )

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(500, json={"error": {"code": "internal", "message": "down"}})

    client = _client(httpx.MockTransport(handler), store)
    with pytest.raises(ApiError):
        client.logout()
    assert store.get("refresh_token") is None
    assert store.get("access_token") is None
