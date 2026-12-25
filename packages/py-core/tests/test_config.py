import json
from pathlib import Path

import pytest

from py_core.config import AppConfig, ProviderConfig, builtin_providers
from py_core.errors import AppError, ErrorCode


def test_builtin_catalog_has_core_providers() -> None:
    providers = builtin_providers()
    for provider_id in ["openai", "anthropic", "gemini", "ollama", "lmstudio"]:
        assert provider_id in providers
    assert providers["ollama"].api_key_env is None


def test_load_missing_file_returns_defaults(tmp_path: Path) -> None:
    config = AppConfig.load(tmp_path / "absent.json")
    assert config.default_provider == "mock"
    assert config.providers == {}


def test_save_and_load_roundtrip(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    config = AppConfig(
        default_provider="local",
        providers={
            "local": ProviderConfig(
                id="local",
                base_url="http://127.0.0.1:9000/v1",
                api_key_env=None,
                models=["m1"],
            )
        },
    )
    config.save(path)
    loaded = AppConfig.load(path)
    assert loaded.default_provider == "local"
    assert loaded.providers["local"].models == ["m1"]


def test_user_provider_overrides_builtin() -> None:
    config = AppConfig(
        providers={
            "openai": ProviderConfig(id="openai", base_url="https://proxy.test/v1", models=["x"])
        }
    )
    merged = config.merged_providers()
    assert merged["openai"].base_url == "https://proxy.test/v1"
    assert merged["openai"].models == ["x"]


def test_invalid_json_is_a_typed_error(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    path.write_text("{", encoding="utf-8")
    with pytest.raises(AppError) as info:
        AppConfig.load(path)
    assert info.value.code == ErrorCode.INVALID_INPUT


def test_unknown_provider_is_a_typed_error() -> None:
    with pytest.raises(AppError) as info:
        AppConfig().provider("missing")
    assert info.value.code == ErrorCode.UNSUPPORTED_PROVIDER


def test_save_writes_valid_json(tmp_path: Path) -> None:
    path = tmp_path / "config.json"
    AppConfig().save(path)
    assert json.loads(path.read_text(encoding="utf-8"))["default_provider"] == "mock"


def test_opencode_provider_uses_go_gateway_and_pricing() -> None:
    providers = builtin_providers()
    opencode = providers["opencode"]
    assert opencode.base_url == "https://opencode.ai/zen/go/v1"
    assert "vision" in opencode.capabilities
    assert opencode.default_model == "deepseek-v4.1-flash"
    price = opencode.pricing["deepseek-v4.1-flash"]
    assert price.input_micros_per_million == 120_000
    assert price.output_micros_per_million == 480_000
