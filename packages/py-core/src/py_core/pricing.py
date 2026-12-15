"""Integer-micros model pricing metadata and deterministic cost estimates."""

from __future__ import annotations

import json
import os
from collections.abc import Iterable, Mapping
from typing import TYPE_CHECKING, Any, Protocol

from pydantic import BaseModel, ConfigDict, Field, ValidationError

from py_core.errors import AppError, ErrorCode

if TYPE_CHECKING:
    from py_core.config import ProviderConfig

TOKENS_PER_MILLION = 1_000_000
PRICING_ENV = "PY_CORE_AI_PRICING"


class UsageLike(Protocol):
    input_tokens: int
    output_tokens: int


class MessageLike(Protocol):
    content: str


class ModelPricing(BaseModel):
    """Price for one million input/output tokens, in integer currency micros."""

    model_config = ConfigDict(extra="forbid")

    input_micros_per_million: int = Field(default=0, ge=0, strict=True)
    output_micros_per_million: int = Field(default=0, ge=0, strict=True)


def estimate_cost_micros(pricing: ModelPricing, usage: UsageLike) -> int:
    """Return the deterministic cost estimate, rounding any fraction up."""

    numerator = (
        usage.input_tokens * pricing.input_micros_per_million
        + usage.output_tokens * pricing.output_micros_per_million
    )
    if numerator <= 0:
        return 0
    return (numerator + TOKENS_PER_MILLION - 1) // TOKENS_PER_MILLION


def estimate_tokens(text: str) -> int:
    """Conservative, deterministic token estimate: four UTF-8 bytes per token."""

    if not text:
        return 0
    return (len(text.encode("utf-8")) + 3) // 4


def estimate_messages_tokens(messages: Iterable[MessageLike]) -> int:
    """Estimate input tokens including a small per-message envelope overhead."""

    return sum(estimate_tokens(message.content) + 4 for message in messages)


def estimate_request_cost_micros(
    pricing: ModelPricing,
    messages: Iterable[MessageLike],
    max_tokens: int,
) -> int:
    """Worst-case deterministic estimate used to enforce caps before a call."""

    input_tokens = estimate_messages_tokens(messages)
    output_tokens = max(max_tokens, 0)
    numerator = (
        input_tokens * pricing.input_micros_per_million
        + output_tokens * pricing.output_micros_per_million
    )
    if numerator <= 0:
        return 0
    return (numerator + TOKENS_PER_MILLION - 1) // TOKENS_PER_MILLION


def _parse_overrides(raw: Any) -> dict[str, dict[str, ModelPricing]]:
    if not isinstance(raw, dict):
        raise ValueError("pricing overrides must be an object")
    overrides: dict[str, dict[str, ModelPricing]] = {}
    for provider_id, models in raw.items():
        if not isinstance(provider_id, str) or not provider_id:
            raise ValueError("provider ids must be non-empty strings")
        if not isinstance(models, dict):
            raise ValueError("provider pricing must be an object keyed by model")
        parsed_models: dict[str, ModelPricing] = {}
        for model, entry in models.items():
            if not isinstance(model, str) or not model:
                raise ValueError("model ids must be non-empty strings")
            if isinstance(entry, ModelPricing):
                parsed_models[model] = entry
            else:
                parsed_models[model] = ModelPricing.model_validate(entry)
        overrides[provider_id] = parsed_models
    return overrides


def parse_pricing_overrides(raw: str) -> dict[str, dict[str, ModelPricing]]:
    """Parse the JSON pricing override map from an environment variable."""

    try:
        decoded: Any = json.loads(raw)
        return _parse_overrides(decoded)
    except (ValueError, ValidationError) as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            f"{PRICING_ENV} must be valid integer-micros pricing JSON",
            details={"env": PRICING_ENV},
        ) from exc


def pricing_overrides_from_env() -> dict[str, dict[str, ModelPricing]]:
    raw = os.environ.get(PRICING_ENV)
    if raw is None or not raw.strip():
        return {}
    return parse_pricing_overrides(raw)


def resolve_model_pricing(
    provider_id: str,
    model: str,
    *,
    providers: Mapping[str, ProviderConfig] | None = None,
    overrides: Mapping[str, Mapping[str, ModelPricing]] | None = None,
) -> ModelPricing:
    """Resolve pricing: explicit/env override, provider config, zero fallback."""

    merged: dict[str, dict[str, ModelPricing]] = pricing_overrides_from_env()
    if overrides:
        for provider_name, models in overrides.items():
            target = merged.setdefault(provider_name, {})
            for model_name, entry in models.items():
                target[model_name] = entry
    provider_override = merged.get(provider_id)
    if provider_override and model in provider_override:
        return provider_override[model]

    catalog: Mapping[str, ProviderConfig]
    if providers is None:
        from py_core.config import builtin_providers

        catalog = builtin_providers()
    else:
        catalog = providers
    config = catalog.get(provider_id)
    if config is None:
        return ModelPricing()
    if model in config.pricing:
        return config.pricing[model]
    return config.default_pricing
