"""Deterministic provider used by tests, demos and CI."""

from __future__ import annotations

from py_core.ai.provider import ProbeResult, Provider
from py_core.ai.types import ChatRequest, ChatResponse, ModelInfo, Role, Usage


class MockProvider(Provider):
    def __init__(self, *, reply_prefix: str = "mock") -> None:
        self._reply_prefix = reply_prefix
        self.requests: list[ChatRequest] = []

    @property
    def id(self) -> str:
        return "mock"

    async def chat(self, request: ChatRequest) -> ChatResponse:
        self.requests.append(request)
        last_user = next(
            (
                message.content
                for message in reversed(request.messages)
                if message.role == Role.USER
            ),
            "",
        )
        text = f"{self._reply_prefix}: {last_user}".strip()
        return ChatResponse(
            provider=self.id,
            model=request.model or "mock-1",
            text=text,
            usage=Usage(
                input_tokens=sum(len(message.content.split()) for message in request.messages),
                output_tokens=len(text.split()),
                total_tokens=sum(len(message.content.split()) for message in request.messages)
                + len(text.split()),
            ),
            finish_reason="stop",
        )

    async def list_models(self) -> list[ModelInfo]:
        return [
            ModelInfo(
                id="mock-1",
                provider=self.id,
                context_window=8192,
                capabilities=["chat"],
                verified=True,
            )
        ]

    async def test(self) -> ProbeResult:
        return ProbeResult(provider=self.id, ok=True, message="mock provider always available")
