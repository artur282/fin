"""Deterministic provider used by tests, demos and CI."""

from __future__ import annotations

import json
from typing import Any

from py_core.ai.provider import ProbeResult, Provider
from py_core.ai.types import ChatRequest, ChatResponse, ModelInfo, Role, Usage

MOCK_RECEIPT: dict[str, Any] = {
    "merchant": "Mock Merchant",
    "date": "2026-01-15",
    "amount_minor": 1250,
    "currency": "EUR",
}
_RECEIPT_FIELDS = frozenset(("merchant", "date", "amount_minor", "currency"))


def _is_receipt_request(request: ChatRequest) -> bool:
    if any(message.images for message in request.messages):
        return True
    schema = request.response_schema or {}
    properties = schema.get("properties")
    return isinstance(properties, dict) and set(properties) >= _RECEIPT_FIELDS


class MockProvider(Provider):
    def __init__(self, *, reply_prefix: str = "mock") -> None:
        self._reply_prefix = reply_prefix
        self.requests: list[ChatRequest] = []

    @property
    def id(self) -> str:
        return "mock"

    async def chat(self, request: ChatRequest) -> ChatResponse:
        self.requests.append(request)
        if _is_receipt_request(request):
            text = json.dumps(MOCK_RECEIPT)
        else:
            last_user = next(
                (
                    message.content
                    for message in reversed(request.messages)
                    if message.role == Role.USER
                ),
                "",
            )
            text = f"{self._reply_prefix}: {last_user}".strip()
        input_tokens = sum(
            len(message.content.split()) + len(message.images) for message in request.messages
        )
        output_tokens = len(text.split())
        return ChatResponse(
            provider=self.id,
            model=request.model or "mock-1",
            text=text,
            usage=Usage(
                input_tokens=input_tokens,
                output_tokens=output_tokens,
                total_tokens=input_tokens + output_tokens,
            ),
            finish_reason="stop",
        )

    async def list_models(self) -> list[ModelInfo]:
        return [
            ModelInfo(
                id="mock-1",
                provider=self.id,
                context_window=8192,
                capabilities=["chat", "vision"],
                verified=True,
            )
        ]

    async def test(self) -> ProbeResult:
        return ProbeResult(provider=self.id, ok=True, message="mock provider always available")
