"""Outbound auth mail: console sink, SMTP backend and test injection."""

from __future__ import annotations

import asyncio
import logging
import smtplib
import ssl
from email.message import EmailMessage
from typing import Protocol

from fin_api.config import Settings

logger = logging.getLogger("fin_api.mailer")


class Mailer(Protocol):
    async def send(self, to: str, subject: str, text: str) -> None: ...


class ConsoleMailer:
    """Development sink. In production it never logs the message body or tokens."""

    def __init__(self, *, environment: str = "development") -> None:
        self._environment = environment

    async def send(self, to: str, subject: str, text: str) -> None:
        if self._environment == "production":
            logger.info(
                "console mailer suppressed message in production to=%s subject=%s", to, subject
            )
            return
        logger.info("console mail to=%s subject=%s\n%s", to, subject, text)


class SmtpMailer:
    """SMTP delivery through the standard library, run outside the event loop."""

    def __init__(
        self,
        *,
        host: str,
        port: int,
        username: str | None,
        password: str | None,
        sender: str,
        starttls: bool,
        timeout: float,
    ) -> None:
        self._host = host
        self._port = port
        self._username = username
        self._password = password
        self._sender = sender
        self._starttls = starttls
        self._timeout = timeout

    async def send(self, to: str, subject: str, text: str) -> None:
        message = EmailMessage()
        message["From"] = self._sender
        message["To"] = to
        message["Subject"] = subject
        message.set_content(text)
        await asyncio.to_thread(self._send_sync, message)

    def _send_sync(self, message: EmailMessage) -> None:
        with smtplib.SMTP(self._host, self._port, timeout=self._timeout) as client:
            client.ehlo()
            if self._starttls:
                client.starttls(context=ssl.create_default_context())
                client.ehlo()
            if self._username is not None:
                client.login(self._username, self._password or "")
            client.send_message(message)


def build_mailer(settings: Settings) -> Mailer:
    if settings.mailer_backend == "smtp":
        if not settings.smtp_host:
            raise ValueError("FIN_SMTP_HOST must be set when FIN_MAILER_BACKEND=smtp")
        return SmtpMailer(
            host=settings.smtp_host,
            port=settings.smtp_port,
            username=settings.smtp_username,
            password=settings.smtp_password,
            sender=settings.mail_from,
            starttls=settings.smtp_starttls,
            timeout=settings.smtp_timeout_seconds,
        )
    return ConsoleMailer(environment=settings.environment)
