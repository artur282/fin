from __future__ import annotations

from collections.abc import Callable

import httpx

from py_core.config import ProviderConfig, ProviderType


def make_config(
    *,
    provider_id: str = "openai",
    provider_type: ProviderType = ProviderType.OPENAI_COMPATIBLE,
    base_url: str = "https://example.test/v1",
    api_key_env: str | None = "TEST_KEY",
    models: tuple[str, ...] = ("test-model",),
    max_retries: int = 0,
) -> ProviderConfig:
    return ProviderConfig(
        id=provider_id,
        type=provider_type,
        base_url=base_url,
        api_key_env=api_key_env,
        models=list(models),
        max_retries=max_retries,
    )


def make_client(handler: Callable[[httpx.Request], httpx.Response]) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.MockTransport(handler))
