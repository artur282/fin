"""Secret-store interfaces. Keys never belong in configuration files or git."""

from __future__ import annotations

import os
from collections.abc import Mapping
from typing import Any, Protocol, runtime_checkable

from py_core.errors import AppError, ErrorCode


@runtime_checkable
class SecretStore(Protocol):
    def get(self, key: str) -> str | None: ...

    def set(self, key: str, value: str) -> None: ...

    def delete(self, key: str) -> None: ...


class MemorySecretStore:
    """Useful for tests and for a single CLI process; never persisted."""

    def __init__(self, values: Mapping[str, str] | None = None) -> None:
        self._values: dict[str, str] = dict(values or {})

    def get(self, key: str) -> str | None:
        return self._values.get(key)

    def set(self, key: str, value: str) -> None:
        self._values[key] = value

    def delete(self, key: str) -> None:
        self._values.pop(key, None)


class EnvSecretStore:
    """Read-only store backed by environment variables, for development and CI."""

    def __init__(self, prefix: str = "") -> None:
        self._prefix = prefix

    def get(self, key: str) -> str | None:
        value = os.environ.get(self._prefix + key)
        return value or None

    def set(self, key: str, value: str) -> None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "environment variables cannot be written at runtime",
            details={"key": key},
        )

    def delete(self, key: str) -> None:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "environment variables cannot be deleted at runtime",
            details={"key": key},
        )


class KeyringSecretStore:
    """OS keyring adapter. The optional keyring dependency is imported lazily."""

    def __init__(self, service: str = "py-core") -> None:
        self._service = service

    def _backend(self) -> Any:
        try:
            import keyring  # type: ignore[import-not-found]
        except ImportError as exc:
            raise AppError(
                ErrorCode.INTERNAL_ERROR,
                "the keyring extra is not installed",
                details={"install": "pip install py-core[keyring]"},
            ) from exc
        return keyring

    def get(self, key: str) -> str | None:
        try:
            value = self._backend().get_password(self._service, key)
            return value if isinstance(value, str) else None
        except Exception:
            return None

    def set(self, key: str, value: str) -> None:
        self._backend().set_password(self._service, key, value)

    def delete(self, key: str) -> None:
        try:
            self._backend().delete_password(self._service, key)
        except Exception:
            return


class ChainSecretStore:
    """Try each store in order. Reads fall through; writes go to the first writable store."""

    def __init__(self, *stores: SecretStore) -> None:
        if not stores:
            raise ValueError("at least one store is required")
        self._stores = stores

    def get(self, key: str) -> str | None:
        for store in self._stores:
            try:
                value = store.get(key)
            except AppError:
                continue
            if value:
                return value
        return None

    def set(self, key: str, value: str) -> None:
        self._stores[0].set(key, value)

    def delete(self, key: str) -> None:
        for store in self._stores:
            try:
                store.delete(key)
            except AppError:
                continue


def default_secret_store(service: str = "py-core") -> SecretStore:
    """Prefer the OS keyring, then fall back to read-only environment variables."""

    return ChainSecretStore(KeyringSecretStore(service), EnvSecretStore())
