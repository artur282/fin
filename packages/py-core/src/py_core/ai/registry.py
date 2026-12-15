"""Provider registry: configuration, secret resolution and lazy adapter construction."""

from __future__ import annotations

import os
from typing import Any

import httpx

from py_core.ai.adapters.anthropic import AnthropicProvider
from py_core.ai.adapters.gemini import GeminiProvider
from py_core.ai.adapters.mock import MockProvider
from py_core.ai.adapters.openai_compatible import OpenAICompatibleProvider
from py_core.ai.provider import ProbeResult, Provider
from py_core.ai.types import ChatRequest, ChatResponse, Message, ModelInfo
from py_core.config import AppConfig, ProviderConfig
from py_core.errors import AppError, ErrorCode
from py_core.keyring import SecretStore, default_secret_store
from py_core.pricing import estimate_cost_micros, resolve_model_pricing


class ProviderRegistry:
    def __init__(
        self,
        config: AppConfig | None = None,
        secret_store: SecretStore | None = None,
        *,
        client: httpx.AsyncClient | None = None,
    ) -> None:
        self.config = config or AppConfig.load()
        self._store = secret_store or default_secret_store()
        self._client = client
        self._configs: dict[str, ProviderConfig] = self.config.merged_providers()
        self._providers: dict[str, Provider] = {"mock": MockProvider()}

    def provider_ids(self) -> list[str]:
        return [
            "mock",
            *sorted(provider_id for provider_id in self._configs if provider_id != "mock"),
        ]

    def provider_config(self, provider_id: str) -> ProviderConfig:
        try:
            return self._configs[provider_id]
        except KeyError as exc:
            raise AppError(
                ErrorCode.UNSUPPORTED_PROVIDER,
                f"unknown provider: {provider_id}",
                details={"provider": provider_id, "available": self.provider_ids()},
            ) from exc

    def provider(self, provider_id: str) -> Provider:
        if provider_id == "mock":
            return self._providers["mock"]
        if provider_id not in self._providers:
            self._providers[provider_id] = self._build(self.provider_config(provider_id))
        return self._providers[provider_id]

    def _resolve_key(self, config: ProviderConfig) -> str | None:
        key = self._store.get(config.id)
        if not key and config.api_key_env:
            key = os.environ.get(config.api_key_env)
        return key or None

    def _build(self, config: ProviderConfig) -> Provider:
        key = self._resolve_key(config)
        if config.type.value == "anthropic":
            return AnthropicProvider(config, key, client=self._client)
        if config.type.value == "gemini":
            return GeminiProvider(config, key, client=self._client)
        return OpenAICompatibleProvider(config, key, client=self._client)

    async def chat(
        self,
        messages: list[Message],
        *,
        provider: str | None = None,
        model: str | None = None,
        temperature: float | None = None,
        max_tokens: int | None = None,
        response_schema: dict[str, Any] | None = None,
    ) -> ChatResponse:
        provider_id = self.config.effective_provider(provider)
        selected = self.provider(provider_id)
        selected_model = model or self.config.effective_model(provider_id)
        if not selected_model:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                f"select a model for provider {provider_id}",
                details={"provider": provider_id},
            )
        request = ChatRequest(
            model=selected_model,
            messages=messages,
            temperature=temperature,
            max_tokens=max_tokens,
            response_schema=response_schema,
        )
        response = await selected.chat(request)
        pricing = resolve_model_pricing(provider_id, selected_model, providers=self._configs)
        response.estimated_cost_micros = estimate_cost_micros(pricing, response.usage)
        return response

    async def models(self, provider: str | None = None) -> list[ModelInfo]:
        if provider:
            return await self.provider(provider).list_models()
        result = await self._providers["mock"].list_models()
        for provider_id, config in sorted(self._configs.items()):
            if provider_id == "mock":
                continue
            result.extend(
                ModelInfo(
                    id=model,
                    provider=provider_id,
                    capabilities=list(config.capabilities),
                    verified=True,
                )
                for model in config.models
            )
        return result

    async def probe(self, provider: str) -> ProbeResult:
        return await self.provider(provider).test()

    async def close(self) -> None:
        for provider in self._providers.values():
            await provider.close()
