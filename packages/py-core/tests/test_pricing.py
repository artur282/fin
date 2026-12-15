"""Pricing metadata and deterministic cost estimates."""

from __future__ import annotations

import json

import pytest
from pydantic import ValidationError

from py_core.ai.pricing import (
    PRICING_ENV,
    ModelPricing,
    estimate_cost_micros,
    estimate_request_cost_micros,
    parse_pricing_overrides,
    resolve_model_pricing,
)
from py_core.ai.registry import ProviderRegistry
from py_core.ai.types import Message, Role, Usage
from py_core.config import AppConfig, ProviderConfig, builtin_providers
from py_core.errors import AppError, ErrorCode
from py_core.keyring import MemorySecretStore
from tests.helpers import make_client


def test_builtin_providers_expose_integer_pricing_for_models() -> None:
    providers = builtin_providers()
    assert providers["mock"].pricing["mock-1"] == ModelPricing()
    openai = providers["openai"]
    mini = openai.pricing["gpt-4.1-mini"]
    assert mini.input_micros_per_million > 0
    assert mini.output_micros_per_million > 0
    assert isinstance(mini.input_micros_per_million, int)
    assert isinstance(mini.output_micros_per_million, int)
    for provider in providers.values():
        for model in provider.models:
            assert isinstance(provider.pricing[model].input_micros_per_million, int)
            assert isinstance(provider.pricing[model].output_micros_per_million, int)


def test_model_pricing_rejects_floats_and_negative_values() -> None:
    with pytest.raises(ValidationError):
        ModelPricing(input_micros_per_million=1.5)  # type: ignore[arg-type]
    with pytest.raises(ValidationError):
        ModelPricing(output_micros_per_million=-1)


def test_estimate_cost_micros_is_deterministic_and_uses_integer_ceiling() -> None:
    pricing = ModelPricing(
        input_micros_per_million=400_000,
        output_micros_per_million=1_600_000,
    )
    usage = Usage(input_tokens=1_000, output_tokens=1_000, total_tokens=2_000)
    assert estimate_cost_micros(pricing, usage) == 2_000
    assert estimate_cost_micros(pricing, usage) == 2_000
    assert estimate_cost_micros(pricing, Usage(input_tokens=1)) == 1
    assert estimate_cost_micros(pricing, Usage()) == 0
    assert estimate_cost_micros(ModelPricing(), usage) == 0


def test_estimate_request_cost_is_deterministic_from_messages_and_max_tokens() -> None:
    pricing = ModelPricing(
        input_micros_per_million=400_000,
        output_micros_per_million=1_600_000,
    )
    messages = [
        Message(role=Role.SYSTEM, content="be brief"),
        Message(role=Role.USER, content="hello"),
    ]
    first = estimate_request_cost_micros(pricing, messages, 900)
    second = estimate_request_cost_micros(pricing, messages, 900)
    assert first == second
    assert first > 0
    assert estimate_request_cost_micros(pricing, messages, 0) < first
    assert estimate_request_cost_micros(ModelPricing(), messages, 900) == 0


def test_env_override_takes_precedence_over_builtin_metadata(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv(
        PRICING_ENV,
        json.dumps(
            {
                "openai": {
                    "gpt-4.1-mini": {
                        "input_micros_per_million": 1,
                        "output_micros_per_million": 2,
                    }
                }
            }
        ),
    )
    pricing = resolve_model_pricing("openai", "gpt-4.1-mini")
    assert pricing == ModelPricing(input_micros_per_million=1, output_micros_per_million=2)
    assert resolve_model_pricing("mock", "mock-1") == ModelPricing()
    assert resolve_model_pricing("unknown", "unknown-model") == ModelPricing()


def test_invalid_env_override_is_a_typed_error(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv(PRICING_ENV, "{not-json")
    with pytest.raises(AppError) as info:
        resolve_model_pricing("openai", "gpt-4.1-mini")
    assert info.value.code == ErrorCode.INVALID_INPUT

    with pytest.raises(AppError) as info:
        parse_pricing_overrides(
            json.dumps({"openai": {"gpt-4.1-mini": {"input_micros_per_million": 1.5}}})
        )
    assert info.value.code == ErrorCode.INVALID_INPUT


async def test_registry_chat_exposes_estimated_cost_micros() -> None:
    import httpx

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "model": "gpt-4.1-mini",
                "choices": [{"message": {"content": "ok"}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 1000, "completion_tokens": 1000, "total_tokens": 2000},
            },
        )

    client = make_client(handler)
    registry = ProviderRegistry(
        AppConfig(), MemorySecretStore({"openai": "test-key"}), client=client
    )
    response = await registry.chat(
        [Message(role=Role.USER, content="hi")],
        provider="openai",
        model="gpt-4.1-mini",
    )
    assert response.estimated_cost_micros == 2_000
    await registry.close()
    await client.aclose()


def test_user_config_pricing_overrides_builtin_defaults() -> None:
    config = AppConfig(
        providers={
            "openai": ProviderConfig(
                id="openai",
                base_url="https://proxy.test/v1",
                models=["gpt-4.1-mini"],
                pricing={
                    "gpt-4.1-mini": ModelPricing(
                        input_micros_per_million=10,
                        output_micros_per_million=20,
                    )
                },
            )
        }
    )
    pricing = config.pricing_for("openai", "gpt-4.1-mini")
    assert pricing.input_micros_per_million == 10
    assert pricing.output_micros_per_million == 20
