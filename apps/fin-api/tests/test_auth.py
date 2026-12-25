"""Auth and device route behaviour."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any
from uuid import uuid4

import httpx
from fastapi import FastAPI

from tests.helpers import DEFAULT_PASSWORD, auth_headers, register

PASSWORD = DEFAULT_PASSWORD


def _client(app: FastAPI) -> httpx.AsyncClient:
    """Bind a client to a specific app instance so mode overrides apply."""

    return httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app, raise_app_exceptions=False),
        base_url="http://test",
    )


def _bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


async def _login(
    client: httpx.AsyncClient,
    *,
    email: str = "user@example.com",
    password: str = PASSWORD,
    device_name: str = "pytest",
    platform: str = "other",
) -> dict[str, Any]:
    response = await client.post(
        "/v1/auth/login",
        json={
            "email": email,
            "password": password,
            "device_name": device_name,
            "platform": platform,
        },
    )
    assert response.status_code == 200, response.text
    body: dict[str, Any] = response.json()
    return body


async def test_register_returns_usable_access_token(client: httpx.AsyncClient) -> None:
    body = await register(client, email="User@Example.com")

    assert body["user"]["email"] == "user@example.com"
    assert body["user"]["base_currency"] == "EUR"
    assert body["user"]["created_at"]
    assert body["tokens"]["token_type"] == "bearer"
    assert body["tokens"]["expires_in"] == 15 * 60
    assert body["tokens"]["access_token"]
    assert body["tokens"]["refresh_token"]

    me = await client.get("/v1/me", headers=_bearer(body["tokens"]["access_token"]))
    assert me.status_code == 200
    assert me.json()["id"] == body["user"]["id"]
    assert me.json()["email"] == "user@example.com"

    devices = await client.get("/v1/devices", headers=_bearer(body["tokens"]["access_token"]))
    assert devices.status_code == 200
    assert [device["name"] for device in devices.json()] == ["Registration"]
    assert devices.json()[0]["platform"] == "other"
    assert devices.json()[0]["revoked_at"] is None


async def test_single_user_registration_is_bootstrap_only(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(single_user=True)
    async with _client(app) as client:
        await register(client, email="owner@example.com")

        response = await client.post(
            "/v1/auth/register",
            json={"email": "second@example.com", "password": PASSWORD, "base_currency": "EUR"},
        )
        assert response.status_code == 403
        error = response.json()["error"]
        assert error["code"] == "forbidden"
        assert error["message"] == "registration is closed"

        login = await _login(client, email="owner@example.com")
        assert login["user"]["email"] == "owner@example.com"


async def test_multi_user_registration_allows_several_users(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(single_user=False)
    async with _client(app) as client:
        first = await register(client, email="one@example.com")
        second = await register(client, email="two@example.com")

        assert first["user"]["id"] != second["user"]["id"]
        for body in (first, second):
            me = await client.get("/v1/me", headers=_bearer(body["tokens"]["access_token"]))
            assert me.status_code == 200
            assert me.json()["id"] == body["user"]["id"]


async def test_duplicate_email_conflicts(client: httpx.AsyncClient) -> None:
    await register(client, email="user@example.com")

    response = await client.post(
        "/v1/auth/register",
        json={"email": "User@Example.com", "password": "another password", "base_currency": "EUR"},
    )
    assert response.status_code == 409
    assert response.json()["error"]["code"] == "conflict"

    # The rejected attempt did not replace the stored account or its password.
    login = await _login(client)
    assert login["user"]["email"] == "user@example.com"
    rejected_password = await client.post(
        "/v1/auth/login",
        json={"email": "user@example.com", "password": "another password"},
    )
    assert rejected_password.status_code == 401


async def test_login_returns_tokens(client: httpx.AsyncClient) -> None:
    await register(client)

    body = await _login(client, device_name="laptop", platform="linux")

    assert body["user"]["email"] == "user@example.com"
    assert body["tokens"]["token_type"] == "bearer"
    assert body["tokens"]["expires_in"] == 15 * 60
    assert body["tokens"]["refresh_token"]

    me = await client.get("/v1/me", headers=_bearer(body["tokens"]["access_token"]))
    assert me.status_code == 200
    assert me.json()["id"] == body["user"]["id"]

    devices = await client.get("/v1/devices", headers=_bearer(body["tokens"]["access_token"]))
    assert devices.json()[0]["name"] == "laptop"
    assert devices.json()[0]["platform"] == "linux"
    assert {device["name"] for device in devices.json()} == {"laptop", "Registration"}


async def test_login_rejects_bad_credentials_without_revealing_the_cause(
    client: httpx.AsyncClient,
) -> None:
    await register(client)

    wrong_password = await client.post(
        "/v1/auth/login",
        json={"email": "user@example.com", "password": "definitely not the password"},
    )
    unknown_email = await client.post(
        "/v1/auth/login",
        json={"email": "nobody@example.com", "password": PASSWORD},
    )

    for response in (wrong_password, unknown_email):
        assert response.status_code == 401
        error = response.json()["error"]
        assert error["code"] == "unauthorized"
        assert error["message"] == "invalid credentials"


async def test_refresh_rotates_then_reuse_revokes_the_device(client: httpx.AsyncClient) -> None:
    await register(client)
    first = (await _login(client, device_name="laptop"))["tokens"]

    rotated = await client.post("/v1/auth/refresh", json={"refresh_token": first["refresh_token"]})
    assert rotated.status_code == 200, rotated.text
    second = rotated.json()
    assert second["refresh_token"] != first["refresh_token"]
    assert second["token_type"] == "bearer"
    assert second["expires_in"] == 15 * 60

    still_valid = await client.get("/v1/me", headers=_bearer(second["access_token"]))
    assert still_valid.status_code == 200

    replay = await client.post("/v1/auth/refresh", json={"refresh_token": first["refresh_token"]})
    assert replay.status_code == 401
    assert replay.json()["error"]["code"] == "unauthorized"

    revoked_access = await client.get("/v1/me", headers=_bearer(second["access_token"]))
    assert revoked_access.status_code == 401
    assert revoked_access.json()["error"]["code"] == "unauthorized"

    revoked_refresh = await client.post(
        "/v1/auth/refresh", json={"refresh_token": second["refresh_token"]}
    )
    assert revoked_refresh.status_code == 401


async def test_refresh_rejects_unknown_tokens(client: httpx.AsyncClient) -> None:
    await register(client)

    response = await client.post("/v1/auth/refresh", json={"refresh_token": "x" * 48})

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"


async def test_refresh_rejects_expired_tokens(make_app: Callable[..., FastAPI]) -> None:
    app = make_app(refresh_token_days=0)
    async with _client(app) as client:
        body = await register(client)

        response = await client.post(
            "/v1/auth/refresh", json={"refresh_token": body["tokens"]["refresh_token"]}
        )

        assert response.status_code == 401
        assert response.json()["error"]["code"] == "unauthorized"


async def test_logout_revokes_the_current_device(client: httpx.AsyncClient) -> None:
    headers = await auth_headers(client)
    assert (await client.get("/v1/me", headers=headers)).status_code == 200

    response = await client.post("/v1/auth/logout", headers=headers)
    assert response.status_code == 204
    assert response.content == b""

    after = await client.get("/v1/me", headers=headers)
    assert after.status_code == 401
    assert after.json()["error"]["code"] == "unauthorized"
    assert (await client.get("/v1/devices", headers=headers)).status_code == 401


async def test_devices_are_listed_newest_first_and_can_be_revoked(
    client: httpx.AsyncClient,
) -> None:
    await register(client, email="owner@example.com")
    laptop = await _login(client, email="owner@example.com", device_name="laptop", platform="linux")
    phone = await _login(client, email="owner@example.com", device_name="phone", platform="android")
    headers = _bearer(phone["tokens"]["access_token"])

    listing = await client.get("/v1/devices", headers=headers)
    assert listing.status_code == 200
    devices = listing.json()
    assert [device["name"] for device in devices] == ["phone", "laptop", "Registration"]
    assert [device["platform"] for device in devices] == ["android", "linux", "other"]
    assert all(device["revoked_at"] is None for device in devices)

    laptop_id = devices[1]["id"]
    deleted = await client.delete(f"/v1/devices/{laptop_id}", headers=headers)
    assert deleted.status_code == 204
    assert deleted.content == b""

    revoked_access = await client.get("/v1/me", headers=_bearer(laptop["tokens"]["access_token"]))
    assert revoked_access.status_code == 401

    after = await client.get("/v1/devices", headers=headers)
    assert after.status_code == 200
    revoked = {device["id"]: device for device in after.json()}[laptop_id]
    assert revoked["revoked_at"] is not None
    assert (await client.get("/v1/me", headers=headers)).status_code == 200


async def test_deleting_a_foreign_or_unknown_device_is_not_found(
    client: httpx.AsyncClient,
) -> None:
    await register(client, email="owner@example.com")
    owner = await _login(client, email="owner@example.com")
    await register(client, email="other@example.com")
    other = await _login(client, email="other@example.com")
    other_headers = _bearer(other["tokens"]["access_token"])

    owner_devices = await client.get(
        "/v1/devices", headers=_bearer(owner["tokens"]["access_token"])
    )
    victim_id = owner_devices.json()[0]["id"]

    foreign = await client.delete(f"/v1/devices/{victim_id}", headers=other_headers)
    assert foreign.status_code == 404
    assert foreign.json()["error"]["code"] == "not_found"

    unknown = await client.delete(f"/v1/devices/{uuid4()}", headers=other_headers)
    assert unknown.status_code == 404

    still_valid = await client.get("/v1/me", headers=_bearer(owner["tokens"]["access_token"]))
    assert still_valid.status_code == 200


async def test_me_requires_a_bearer_token(client: httpx.AsyncClient) -> None:
    response = await client.get("/v1/me")

    assert response.status_code == 401
    error = response.json()["error"]
    assert error["code"] == "unauthorized"
    assert error["message"] == "missing bearer token"


async def test_unknown_auth_path_keeps_the_error_envelope(client: httpx.AsyncClient) -> None:
    response = await client.get("/v1/auth/does-not-exist")

    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"


async def test_login_sets_http_only_refresh_cookie(client: httpx.AsyncClient) -> None:
    await register(client)

    response = await client.post(
        "/v1/auth/login",
        json={"email": "user@example.com", "password": PASSWORD, "device_name": "browser"},
    )
    assert response.status_code == 200
    set_cookie = response.headers["set-cookie"]
    assert "fin_refresh=" in set_cookie
    assert "HttpOnly" in set_cookie
    assert "Path=/v1/auth" in set_cookie
    assert "SameSite=lax" in set_cookie
    assert client.cookies.get("fin_refresh")


async def test_refresh_accepts_cookie_only(client: httpx.AsyncClient) -> None:
    await register(client)

    response = await client.post("/v1/auth/refresh", json={})

    assert response.status_code == 200, response.text
    body = response.json()
    assert body["access_token"]
    assert body["refresh_token"]
    assert "fin_refresh=" in response.headers["set-cookie"]
    me = await client.get("/v1/me", headers=_bearer(body["access_token"]))
    assert me.status_code == 200


async def test_refresh_without_token_or_cookie_is_unauthorized(
    client: httpx.AsyncClient,
) -> None:
    await register(client)
    client.cookies.clear()

    response = await client.post("/v1/auth/refresh", json={})

    assert response.status_code == 401
    assert response.json()["error"]["code"] == "unauthorized"


async def test_logout_clears_the_refresh_cookie(client: httpx.AsyncClient) -> None:
    await register(client)
    login = await _login(client)
    headers = _bearer(login["tokens"]["access_token"])

    response = await client.post("/v1/auth/logout", headers=headers)

    assert response.status_code == 204
    assert "fin_refresh=" in response.headers["set-cookie"]
    assert 'fin_refresh=""' in response.headers["set-cookie"]

    client.cookies.clear()
    client.cookies.set("fin_refresh", login["tokens"]["refresh_token"], path="/v1/auth")
    rejected = await client.post("/v1/auth/refresh", json={})
    assert rejected.status_code == 401


async def test_registration_status_tracks_single_user_bootstrap(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(single_user=True)
    async with _client(app) as client:
        before = await client.get("/v1/auth/registration-status")
        assert before.status_code == 200, before.text
        assert before.json() == {"registration_open": True, "single_user": True}
        assert before.headers.get("cache-control") == "no-store"

        await register(client, email="owner@example.com")

        after = await client.get("/v1/auth/registration-status")
        assert after.status_code == 200, after.text
        assert after.json() == {"registration_open": False, "single_user": True}


async def test_registration_status_stays_open_in_multi_user_mode(
    make_app: Callable[..., FastAPI],
) -> None:
    app = make_app(single_user=False)
    async with _client(app) as client:
        await register(client, email="one@example.com")
        both = await client.get("/v1/auth/registration-status")
        assert both.status_code == 200, both.text
        assert both.json() == {"registration_open": True, "single_user": False}
        await register(client, email="two@example.com")
        still_open = await client.get("/v1/auth/registration-status")
        assert still_open.json() == {"registration_open": True, "single_user": False}
