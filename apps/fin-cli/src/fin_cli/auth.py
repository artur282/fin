"""Token storage and access-token freshness backed by the OS keyring."""

from __future__ import annotations

import time
from collections.abc import Callable

from py_core.keyring import SecretStore

from fin_cli.config import (
    ACCESS_SKEW_SECONDS,
    KEY_ACCESS_EXPIRES_AT,
    KEY_ACCESS_TOKEN,
    KEY_API_URL,
    KEY_EMAIL,
    KEY_REFRESH_TOKEN,
)


class AuthSession:
    """Reads and writes the session keys through a SecretStore.

    The access token is cached with its expiry. The refresh token is the only
    long-lived credential; a refresh rotates both and the new values replace
    the old ones atomically enough for a single CLI process.
    """

    def __init__(self, store: SecretStore, *, clock: Callable[[], float] = time.time) -> None:
        self._store = store
        self._clock = clock

    def configured_api_url(self) -> str | None:
        return self._store.get(KEY_API_URL)

    def email(self) -> str | None:
        return self._store.get(KEY_EMAIL)

    def has_session(self) -> bool:
        return bool(self._store.get(KEY_REFRESH_TOKEN))

    def refresh_token(self) -> str | None:
        return self._store.get(KEY_REFRESH_TOKEN)

    def access_token(self) -> str | None:
        token = self._store.get(KEY_ACCESS_TOKEN)
        raw_expiry = self._store.get(KEY_ACCESS_EXPIRES_AT)
        if not token or not raw_expiry:
            return None
        try:
            expires_at = float(raw_expiry)
        except ValueError:
            return None
        if expires_at <= self._clock() + ACCESS_SKEW_SECONDS:
            return None
        return token

    def store_login(
        self,
        *,
        api_url: str,
        email: str,
        access_token: str,
        refresh_token: str,
        expires_in: int,
    ) -> None:
        self._store.set(KEY_API_URL, api_url)
        self._store.set(KEY_EMAIL, email)
        self.update_tokens(
            access_token=access_token,
            refresh_token=refresh_token,
            expires_in=expires_in,
        )

    def update_tokens(self, *, access_token: str, refresh_token: str, expires_in: int) -> None:
        self._store.set(KEY_ACCESS_TOKEN, access_token)
        self._store.set(KEY_ACCESS_EXPIRES_AT, str(self._clock() + expires_in))
        self._store.set(KEY_REFRESH_TOKEN, refresh_token)

    def set_email(self, email: str) -> None:
        self._store.set(KEY_EMAIL, email)

    def clear(self) -> None:
        for key in (
            KEY_ACCESS_TOKEN,
            KEY_ACCESS_EXPIRES_AT,
            KEY_REFRESH_TOKEN,
            KEY_EMAIL,
        ):
            self._store.delete(key)
