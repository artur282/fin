"""Per-invocation CLI context: settings, auth and one API client."""

from __future__ import annotations

import os
from dataclasses import dataclass

from py_core.keyring import ChainSecretStore, EnvSecretStore, KeyringSecretStore, SecretStore

from fin_cli.auth import AuthSession
from fin_cli.client import ApiClient
from fin_cli.config import DEFAULT_API_URL, ENV_PREFIX, KEYRING_SERVICE


@dataclass
class CliContext:
    api_url: str
    json_output: bool
    no_ai: bool
    provider: str | None
    model: str | None
    auth: AuthSession
    client: ApiClient


def default_store() -> SecretStore:
    """Read the OS keyring, then environment variables for CI."""

    return ChainSecretStore(
        KeyringSecretStore(KEYRING_SERVICE),
        EnvSecretStore(ENV_PREFIX),
    )


def build_context(
    *,
    api_url: str | None = None,
    json_output: bool = False,
    no_ai: bool = False,
    provider: str | None = None,
    model: str | None = None,
    store: SecretStore | None = None,
) -> CliContext:
    auth = AuthSession(store or default_store())
    resolved = (
        api_url
        or os.environ.get(f"{ENV_PREFIX}API_URL")
        or auth.configured_api_url()
        or DEFAULT_API_URL
    ).rstrip("/")
    return CliContext(
        api_url=resolved,
        json_output=json_output,
        no_ai=no_ai,
        provider=provider,
        model=model,
        auth=auth,
        client=ApiClient(resolved, auth),
    )
