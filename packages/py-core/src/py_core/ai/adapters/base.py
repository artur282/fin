"""HTTP base class with retries, timeouts and error mapping."""

from __future__ import annotations

import asyncio
from typing import Any

import httpx

from py_core.ai.provider import ProbeResult, Provider
from py_core.ai.types import ChatRequest, ModelInfo
from py_core.config import ProviderConfig
from py_core.errors import AppError, ErrorCode


class HttpProvider(Provider):
    def __init__(
        self,
        config: ProviderConfig,
        api_key: str | None = None,
        *,
        client: httpx.AsyncClient | None = None,
    ) -> None:
        self._config = config
        self._api_key = api_key
        self._client = client or httpx.AsyncClient(timeout=config.timeout_ms / 1000)
        self._owns_client = client is None

    @property
    def id(self) -> str:
        return self._config.id

    @property
    def config(self) -> ProviderConfig:
        return self._config

    def _default_headers(self) -> dict[str, str]:
        headers = {"content-type": "application/json"}
        if self._api_key:
            headers["authorization"] = f"Bearer {self._api_key}"
        headers.update(self._config.extra_headers)
        return headers

    def _require_api_key(self) -> None:
        if self._config.api_key_env and not self._api_key:
            raise AppError(
                ErrorCode.MISSING_API_KEY,
                f"{self.id} requires {self._config.api_key_env}",
                details={"provider": self.id, "env": self._config.api_key_env},
            )

    async def _request(
        self,
        method: str,
        path: str,
        *,
        json: dict[str, Any] | None = None,
        headers: dict[str, str] | None = None,
    ) -> dict[str, Any]:
        url = self._config.base_url + path
        merged_headers = {**self._default_headers(), **(headers or {})}
        last_error: Exception | None = None
        for attempt in range(self._config.max_retries + 1):
            try:
                response = await self._client.request(
                    method, url, json=json, headers=merged_headers
                )
            except (httpx.TimeoutException, httpx.TransportError) as exc:
                last_error = exc
                if attempt < self._config.max_retries:
                    await asyncio.sleep(0.25 * (2**attempt))
                    continue
                raise AppError(
                    ErrorCode.NETWORK_ERROR,
                    f"{self.id} request failed",
                    details={"provider": self.id, "reason": type(exc).__name__},
                ) from exc

            if response.status_code == 429:
                if attempt < self._config.max_retries:
                    await asyncio.sleep(0.25 * (2**attempt))
                    continue
                raise AppError(
                    ErrorCode.RATE_LIMITED,
                    f"{self.id} rate limit reached",
                    details={"provider": self.id, "status": response.status_code},
                )
            if response.status_code >= 500:
                if attempt < self._config.max_retries:
                    await asyncio.sleep(0.25 * (2**attempt))
                    continue
                raise AppError(
                    ErrorCode.NETWORK_ERROR,
                    f"{self.id} is unavailable",
                    details={"provider": self.id, "status": response.status_code},
                )
            if response.status_code in (401, 403):
                raise AppError(
                    ErrorCode.MISSING_API_KEY,
                    f"{self.id} rejected the API key",
                    details={"provider": self.id, "status": response.status_code},
                )
            if response.status_code >= 400:
                raise AppError(
                    ErrorCode.AI_UNAVAILABLE,
                    f"{self.id} rejected the request",
                    details={
                        "provider": self.id,
                        "status": response.status_code,
                        "body": response.text[:300],
                    },
                )
            try:
                payload = response.json()
            except ValueError as exc:
                raise AppError(
                    ErrorCode.AI_INVALID_RESPONSE,
                    f"{self.id} returned non-JSON output",
                    details={"provider": self.id},
                ) from exc
            if not isinstance(payload, dict):
                raise AppError(
                    ErrorCode.AI_INVALID_RESPONSE,
                    f"{self.id} returned an unexpected payload",
                    details={"provider": self.id},
                )
            return payload
        raise AppError(
            ErrorCode.NETWORK_ERROR,
            f"{self.id} request failed",
            details={
                "provider": self.id,
                "reason": type(last_error).__name__ if last_error else "unknown",
            },
        )

    async def list_models(self) -> list[ModelInfo]:
        return [
            ModelInfo(
                id=model,
                provider=self.id,
                capabilities=list(self._config.capabilities),
                verified=True,
            )
            for model in self._config.models
        ]

    async def test(self) -> ProbeResult:
        try:
            self._require_api_key()
        except AppError as exc:
            return ProbeResult(provider=self.id, ok=False, message=exc.message)
        return ProbeResult(provider=self.id, ok=True, message="configured")

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    def _require_model(self, request: ChatRequest) -> str:
        model = request.model or self._config.default_model
        if not model:
            raise AppError(
                ErrorCode.INVALID_INPUT,
                f"a model is required for {self.id}",
                details={"provider": self.id},
            )
        return model
