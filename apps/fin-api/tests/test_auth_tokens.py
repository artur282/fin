"""Password reset, email verification and cookie cleanup."""

from __future__ import annotations

import re
from collections.abc import Callable
from typing import Any

import httpx
from fastapi import FastAPI

from tests.helpers import (
    DEFAULT_PASSWORD,
    RecordingMailer,
    register,
)

NEW_PASSWORD = "a different strong password"
_INVALID_TOKEN = "invalid or expired token"


def _client(app: FastAPI) -> httpx.AsyncClient:
    return httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app, raise_app_exceptions=False),
        base_url="http://test",
    )


def _bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def _token_from_mail(mail: Any, route: str) -> str:
    match = re.search(rf"{re.escape(route)}\?token=([A-Za-z0-9_\-]+)", mail.text)
    assert match, mail.text
    return match.group(1)


async def _login(
    client: httpx.AsyncClient,
    *,
    email: str = "user@example.com",
    password: str = DEFAULT_PASSWORD,
) -> httpx.Response:
    return await client.post(
        "/v1/auth/login",
        json={"email": email, "password": password, "device_name": "pytest"},
    )


async def test_forgot_password_is_generic_and_mails_known_accounts(
    make_app: Callable[..., FastAPI],
) -> None:
    mailer = RecordingMailer()
    app = make_app(mailer=mailer)
    async with _client(app) as client:
        await register(client, email="user@example.com")

        known = await client.post("/v1/auth/password/forgot", json={"email": "User@Example.com"})
        unknown = await client.post(
            "/v1/auth/password/forgot", json={"email": "nobody@example.com"}
        )

    assert known.status_code == 202, known.text
    assert unknown.status_code == 202, unknown.text
    assert known.json() == unknown.json()
    assert set(known.json()) == {"message"}
    assert len(mailer.sent) == 1
    mail = mailer.sent[0]
    assert mail.to == "user@example.com"
    token = _token_from_mail(mail, "/reset-password")
    assert f"http://localhost:5173/reset-password?token={token}" in mail.text


async def test_reset_password_consumes_token_revokes_devices_and_clears_cookie(
    make_app: Callable[..., FastAPI],
) -> None:
    mailer = RecordingMailer()
    app = make_app(mailer=mailer)
    async with _client(app) as client:
        await register(client, email="user@example.com")
        laptop = await _login(client)
        assert laptop.status_code == 200, laptop.text
        phone = await client.post(
            "/v1/auth/login",
            json={
                "email": "user@example.com",
                "password": DEFAULT_PASSWORD,
                "device_name": "phone",
            },
        )
        assert phone.status_code == 200, phone.text
        laptop_access = laptop.json()["tokens"]["access_token"]
        phone_access = phone.json()["tokens"]["access_token"]
        laptop_refresh = laptop.json()["tokens"]["refresh_token"]
        assert (await client.get("/v1/me", headers=_bearer(laptop_access))).status_code == 200

        forgot = await client.post("/v1/auth/password/forgot", json={"email": "user@example.com"})
        assert forgot.status_code == 202
        token = _token_from_mail(mailer.sent[-1], "/reset-password")

        reset = await client.post(
            "/v1/auth/password/reset",
            json={"token": token, "new_password": NEW_PASSWORD},
        )

        assert reset.status_code == 204, reset.text
        assert reset.content == b""
        set_cookie = reset.headers["set-cookie"]
        assert "fin_refresh=" in set_cookie
        assert 'fin_refresh=""' in set_cookie
        assert "Path=/v1/auth" in set_cookie

        for access in (laptop_access, phone_access):
            after = await client.get("/v1/me", headers=_bearer(access))
            assert after.status_code == 401, after.text
            assert after.json()["error"]["code"] == "unauthorized"
        refresh = await client.post("/v1/auth/refresh", json={"refresh_token": laptop_refresh})
        assert refresh.status_code == 401

        old_password = await _login(client)
        assert old_password.status_code == 401
        assert (await _login(client, password=NEW_PASSWORD)).status_code == 200


async def test_reset_token_is_single_use(make_app: Callable[..., FastAPI]) -> None:
    mailer = RecordingMailer()
    app = make_app(mailer=mailer)
    async with _client(app) as client:
        await register(client)
        await client.post("/v1/auth/password/forgot", json={"email": "user@example.com"})
        token = _token_from_mail(mailer.sent[-1], "/reset-password")

        first = await client.post(
            "/v1/auth/password/reset",
            json={"token": token, "new_password": NEW_PASSWORD},
        )
        assert first.status_code == 204, first.text

        second = await client.post(
            "/v1/auth/password/reset",
            json={"token": token, "new_password": "another strong password"},
        )
        assert second.status_code == 400, second.text
        error = second.json()["error"]
        assert error["code"] == "invalid_input"
        assert error["message"] == _INVALID_TOKEN

        assert (await _login(client)).status_code == 401
        assert (await _login(client, password=NEW_PASSWORD)).status_code == 200
        assert (await _login(client, password="another strong password")).status_code == 401


async def test_reset_rejects_expired_and_unknown_tokens_without_changes(
    make_app: Callable[..., FastAPI],
) -> None:
    mailer = RecordingMailer()
    app = make_app(mailer=mailer, password_reset_token_minutes=0)
    async with _client(app) as client:
        await register(client)
        await client.post("/v1/auth/password/forgot", json={"email": "user@example.com"})
        expired_token = _token_from_mail(mailer.sent[-1], "/reset-password")

        expired = await client.post(
            "/v1/auth/password/reset",
            json={"token": expired_token, "new_password": NEW_PASSWORD},
        )
        unknown = await client.post(
            "/v1/auth/password/reset",
            json={"token": "not-a-real-token", "new_password": NEW_PASSWORD},
        )

        for response in (expired, unknown):
            assert response.status_code == 400, response.text
            error = response.json()["error"]
            assert error["code"] == "invalid_input"
            assert error["message"] == _INVALID_TOKEN

        login = await _login(client)
        assert login.status_code == 200


async def test_verification_required_register_gates_login_until_verified(
    make_app: Callable[..., FastAPI],
) -> None:
    mailer = RecordingMailer()
    app = make_app(mailer=mailer, email_verification_required=True)
    async with _client(app) as client:
        registered = await client.post(
            "/v1/auth/register",
            json={
                "email": "User@Example.com",
                "password": DEFAULT_PASSWORD,
                "base_currency": "EUR",
            },
        )

        assert registered.status_code == 201, registered.text
        body = registered.json()
        assert set(body) == {
            "id",
            "email",
            "base_currency",
            "preferred_language",
            "onboarding_completed",
            "created_at",
        }
        assert body["email"] == "user@example.com"
        assert "tokens" not in body
        assert client.cookies.get("fin_refresh") is None
        assert len(mailer.sent) == 1
        mail = mailer.sent[0]
        assert mail.to == "user@example.com"
        token = _token_from_mail(mail, "/verify-email")
        assert f"http://localhost:5173/verify-email?token={token}" in mail.text

        wrong = await _login(client, password="definitely not the password")
        assert wrong.status_code == 401
        assert wrong.json()["error"]["message"] == "invalid credentials"

        blocked = await _login(client)
        assert blocked.status_code == 403, blocked.text
        error = blocked.json()["error"]
        assert error["code"] == "forbidden"
        assert error["message"] == "email is not verified"
        assert client.cookies.get("fin_refresh") is None

        verified = await client.post("/v1/auth/email/verify", json={"token": token})
        assert verified.status_code == 204, verified.text
        assert verified.content == b""

        reuse = await client.post("/v1/auth/email/verify", json={"token": token})
        assert reuse.status_code == 400
        assert reuse.json()["error"]["code"] == "invalid_input"
        assert reuse.json()["error"]["message"] == _INVALID_TOKEN

        login = await _login(client)
        assert login.status_code == 200, login.text
        assert login.json()["tokens"]["access_token"]


async def test_email_verify_rejects_expired_tokens(
    make_app: Callable[..., FastAPI],
) -> None:
    mailer = RecordingMailer()
    app = make_app(
        mailer=mailer,
        email_verification_required=True,
        email_verification_token_minutes=0,
    )
    async with _client(app) as client:
        await client.post(
            "/v1/auth/register",
            json={"email": "user@example.com", "password": DEFAULT_PASSWORD},
        )
        token = _token_from_mail(mailer.sent[-1], "/verify-email")

        response = await client.post("/v1/auth/email/verify", json={"token": token})

        assert response.status_code == 400
        assert response.json()["error"]["code"] == "invalid_input"
        assert response.json()["error"]["message"] == _INVALID_TOKEN
        assert (await _login(client)).status_code == 403


async def test_email_resend_is_generic_and_sends_a_new_verification_link(
    make_app: Callable[..., FastAPI],
) -> None:
    mailer = RecordingMailer()
    app = make_app(mailer=mailer, email_verification_required=True)
    async with _client(app) as client:
        await client.post(
            "/v1/auth/register",
            json={"email": "user@example.com", "password": DEFAULT_PASSWORD},
        )
        first_token = _token_from_mail(mailer.sent[0], "/verify-email")

        unknown = await client.post("/v1/auth/email/resend", json={"email": "nobody@example.com"})
        known = await client.post("/v1/auth/email/resend", json={"email": "User@Example.com"})
        assert unknown.status_code == 202, unknown.text
        assert known.status_code == 202, known.text
        assert unknown.json() == known.json()
        assert set(known.json()) == {"message"}
        assert len(mailer.sent) == 2
        second_mail = mailer.sent[1]
        assert second_mail.to == "user@example.com"
        second_token = _token_from_mail(second_mail, "/verify-email")
        assert second_token != first_token

        verified = await client.post("/v1/auth/email/verify", json={"token": second_token})
        assert verified.status_code == 204
        assert (await _login(client)).status_code == 200

        again = await client.post("/v1/auth/email/resend", json={"email": "user@example.com"})
        assert again.status_code == 202
        assert len(mailer.sent) == 2


async def test_delete_me_clears_the_refresh_cookie(client: httpx.AsyncClient) -> None:
    await register(client)
    login = await _login(client)
    assert login.status_code == 200

    response = await client.request(
        "DELETE",
        "/v1/me",
        json={"password": DEFAULT_PASSWORD, "confirm": "DELETE"},
        headers=_bearer(login.json()["tokens"]["access_token"]),
    )

    assert response.status_code == 204, response.text
    assert response.content == b""
    set_cookie = response.headers["set-cookie"]
    assert "fin_refresh=" in set_cookie
    assert 'fin_refresh=""' in set_cookie
    assert "Path=/v1/auth" in set_cookie


async def test_default_registration_and_login_contract_is_unchanged(
    client: httpx.AsyncClient,
) -> None:
    body = await register(client, email="default@example.com")

    assert body["tokens"]["access_token"]
    assert body["tokens"]["refresh_token"]
    login = await _login(client, email="default@example.com")
    assert login.status_code == 200
    assert login.json()["user"]["email"] == "default@example.com"
    refreshed = await client.post(
        "/v1/auth/refresh", json={"refresh_token": body["tokens"]["refresh_token"]}
    )
    assert refreshed.status_code == 200
