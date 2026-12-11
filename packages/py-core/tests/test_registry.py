import httpx
import pytest

from py_core.ai.registry import ProviderRegistry
from py_core.ai.types import Message, Role
from py_core.config import AppConfig, ProviderConfig
from py_core.errors import AppError, ErrorCode
from py_core.keyring import MemorySecretStore
from tests.helpers import make_client


async def test_mock_chat_needs_no_key() -> None:
    registry = ProviderRegistry(AppConfig(), MemorySecretStore())
    response = await registry.chat([Message(role=Role.USER, content="hola")], provider="mock")
    assert response.text == "mock: hola"
    await registry.close()


async def test_models_include_builtins_and_user_provider() -> None:
    config = AppConfig(
        providers={
            "local": ProviderConfig(
                id="local",
                base_url="http://127.0.0.1:9000/v1",
                api_key_env=None,
                models=["local-model"],
            )
        }
    )
    registry = ProviderRegistry(config, MemorySecretStore())
    models = await registry.models()
    assert any(model.id == "mock-1" and model.provider == "mock" for model in models)
    assert any(model.id == "gpt-4.1-mini" and model.provider == "openai" for model in models)
    assert any(model.id == "local-model" and model.provider == "local" for model in models)
    await registry.close()


async def test_user_override_replaces_builtin_url() -> None:
    config = AppConfig(
        providers={
            "openai": ProviderConfig(id="openai", base_url="https://proxy.test/v1", models=["x"])
        }
    )
    registry = ProviderRegistry(config, MemorySecretStore())
    assert registry.provider_config("openai").base_url == "https://proxy.test/v1"
    await registry.close()


async def test_probe_without_key_is_not_ready() -> None:
    config = AppConfig()
    registry = ProviderRegistry(config, MemorySecretStore())
    result = await registry.probe("openai")
    assert result.ok is False
    assert result.provider == "openai"
    await registry.close()


async def test_unknown_provider_is_typed() -> None:
    registry = ProviderRegistry(AppConfig(), MemorySecretStore())
    with pytest.raises(AppError) as info:
        registry.provider("missing")
    assert info.value.code == ErrorCode.UNSUPPORTED_PROVIDER
    await registry.close()


async def test_registry_uses_injected_http_client() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"choices": [{"message": {"content": "ok"}}]})

    client = make_client(handler)
    config = AppConfig(
        providers={
            "local": ProviderConfig(
                id="local",
                base_url="https://local.test/v1",
                api_key_env=None,
                models=["m"],
                max_retries=0,
            )
        }
    )
    registry = ProviderRegistry(config, MemorySecretStore(), client=client)
    response = await registry.chat(
        [Message(role=Role.USER, content="hi")], provider="local", model="m"
    )
    assert response.text == "ok"
    await registry.close()
    await client.aclose()
