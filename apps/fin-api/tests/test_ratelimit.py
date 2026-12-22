"""In-memory rate limiting behaviour on auth routes."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import httpx
import pytest
from fastapi import FastAPI

from fin_api.ratelimit import RateLimiter


def _client(app: FastAPI) -> httpx.AsyncClient:
    return httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app, raise_app_exceptions=False),
        base_url="http://test",
    )


@pytest.mark.parametrize(
    ("path", "payload", "first_status"),
    [
        (
            "/v1/auth/register",
            {"email": "first@example.com", "password": "correct horse battery staple"},
            201,
        ),
        (
            "/v1/auth/login",
            {"email": "nobody@example.com", "password": "definitely wrong"},
            401,
        ),
        ("/v1/auth/refresh", {"refresh_token": "x" * 48}, 401),
        ("/v1/auth/password/forgot", {"email": "nobody@example.com"}, 202),
        (
            "/v1/auth/password/reset",
            {"token": "not-a-real-token", "new_password": "another strong password"},
            400,
        ),
        ("/v1/auth/email/verify", {"token": "not-a-real-token"}, 400),
        ("/v1/auth/email/resend", {"email": "nobody@example.com"}, 202),
    ],
)
async def test_auth_routes_return_typed_429_when_rate_limited(
    make_app: Callable[..., FastAPI],
    path: str,
    payload: dict[str, Any],
    first_status: int,
) -> None:
    app = make_app(
        rate_limit_enabled=True,
        rate_limit_auth_requests=1,
        rate_limit_refresh_requests=1,
    )
    async with _client(app) as client:
        first = await client.post(path, json=payload)
        assert first.status_code == first_status, first.text

        blocked = await client.post(path, json=payload)

        assert blocked.status_code == 429, blocked.text
        error = blocked.json()["error"]
        assert error["code"] == "rate_limited"
        assert error["message"] == "rate limit exceeded"


async def test_refresh_bucket_has_its_own_higher_default_limit(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(rate_limit_enabled=True, rate_limit_auth_requests=1)
    async with _client(app) as client:
        for _ in range(3):
            response = await client.post("/v1/auth/refresh", json={"refresh_token": "x" * 48})
            assert response.status_code == 401, response.text


async def test_rate_limit_is_disabled_by_default_in_test_environment(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(rate_limit_auth_requests=1)
    async with _client(app) as client:
        for _ in range(3):
            response = await client.post(
                "/v1/auth/login",
                json={"email": "nobody@example.com", "password": "definitely wrong"},
            )
            assert response.status_code == 401, response.text


async def test_rate_limit_buckets_are_isolated_and_configurable(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(
        rate_limit_enabled=True,
        rate_limit_auth_requests=5,
        rate_limit_buckets={"login": 1},
    )
    async with _client(app) as client:
        login_payload = {"email": "nobody@example.com", "password": "definitely wrong"}
        assert (await client.post("/v1/auth/login", json=login_payload)).status_code == 401
        assert (await client.post("/v1/auth/login", json=login_payload)).status_code == 429

        registered = await client.post(
            "/v1/auth/register",
            json={"email": "new@example.com", "password": "correct horse battery staple"},
        )
        assert registered.status_code == 201, registered.text


async def test_rate_limiter_allows_after_window_and_prunes_stale_keys() -> None:
    now = [0.0]
    limiter = RateLimiter(clock=lambda: now[0])
    limiter.check("login", "203.0.113.1", limit=1, window_seconds=10)
    assert limiter.active_key_count == 1

    now[0] = 10.0
    limiter.check("login", "203.0.113.1", limit=1, window_seconds=10)
    assert limiter.active_key_count == 1

    now[0] = 20.0
    limiter.check("login", "203.0.113.2", limit=1, window_seconds=10)
    assert limiter.active_key_count == 1
