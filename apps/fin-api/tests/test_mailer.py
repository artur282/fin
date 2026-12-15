"""Mailer backends, production safety and configuration."""

from __future__ import annotations

import logging
import smtplib
from email.message import EmailMessage

import pytest
from pydantic import ValidationError

from fin_api.config import Settings
from fin_api.mailer import ConsoleMailer, SmtpMailer, build_mailer

_TOKEN = "super-secret-token-value"


async def test_console_mailer_never_logs_tokens_in_production(
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.DEBUG)
    mailer = ConsoleMailer(environment="production")

    await mailer.send(
        to="user@example.com",
        subject="Reset your Fin password",
        text=f"http://localhost:5173/reset-password?token={_TOKEN}",
    )

    assert _TOKEN not in caplog.text


async def test_console_mailer_logs_body_outside_production(
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.INFO)
    mailer = ConsoleMailer(environment="development")

    await mailer.send(
        to="user@example.com",
        subject="Reset your Fin password",
        text=f"http://localhost:5173/reset-password?token={_TOKEN}",
    )

    assert _TOKEN in caplog.text


def test_production_verification_requires_smtp_configuration() -> None:
    with pytest.raises(ValidationError, match="FIN_MAILER_BACKEND=smtp"):
        Settings(
            _env_file=None,
            environment="production",
            jwt_secret="x" * 40,
            email_verification_required=True,
            mailer_backend="console",
        )


def test_smtp_backend_requires_a_host() -> None:
    with pytest.raises(ValidationError, match="FIN_SMTP_HOST"):
        Settings(_env_file=None, mailer_backend="smtp")


def test_build_mailer_selects_the_configured_backend() -> None:
    console = build_mailer(Settings(_env_file=None, mailer_backend="console"))
    assert isinstance(console, ConsoleMailer)

    smtp = build_mailer(
        Settings(_env_file=None, mailer_backend="smtp", smtp_host="smtp.example.com")
    )
    assert isinstance(smtp, SmtpMailer)


async def test_smtp_mailer_sends_through_stdlib_without_network(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    sent: list[EmailMessage] = []

    class FakeSMTP:
        def __init__(self, host: str, port: int, timeout: float) -> None:
            self.host = host
            self.port = port
            self.timeout = timeout
            self.ehlo_calls = 0
            self.starttls_calls = 0
            self.login_args: tuple[str, str] | None = None

        def __enter__(self) -> FakeSMTP:
            return self

        def __exit__(self, *args: object) -> bool:
            return False

        def ehlo(self) -> None:
            self.ehlo_calls += 1

        def starttls(self, context: object | None = None) -> None:
            self.starttls_calls += 1

        def login(self, username: str, password: str) -> None:
            self.login_args = (username, password)

        def send_message(self, message: EmailMessage) -> None:
            assert self.host == "smtp.example.com"
            assert self.port == 2525
            assert self.timeout == 5.0
            assert self.starttls_calls == 1
            assert self.login_args == ("mailer", "smtp-secret")
            sent.append(message)

    monkeypatch.setattr(smtplib, "SMTP", FakeSMTP)
    mailer = SmtpMailer(
        host="smtp.example.com",
        port=2525,
        username="mailer",
        password="smtp-secret",
        sender="Fin <fin@example.com>",
        starttls=True,
        timeout=5.0,
    )

    await mailer.send(
        to="user@example.com",
        subject="Reset your Fin password",
        text="reset body",
    )

    assert len(sent) == 1
    message = sent[0]
    assert message["To"] == "user@example.com"
    assert message["From"] == "Fin <fin@example.com>"
    assert message["Subject"] == "Reset your Fin password"
    assert "reset body" in message.get_content()
