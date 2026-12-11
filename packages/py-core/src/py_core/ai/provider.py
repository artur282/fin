"""The small provider contract every adapter implements."""

from __future__ import annotations

from abc import ABC, abstractmethod
from collections.abc import AsyncIterator

from pydantic import BaseModel

from py_core.ai.types import ChatRequest, ChatResponse, ModelInfo


class ProbeResult(BaseModel):
    provider: str
    ok: bool
    message: str


class Provider(ABC):
    @property
    @abstractmethod
    def id(self) -> str: ...

    @abstractmethod
    async def chat(self, request: ChatRequest) -> ChatResponse: ...

    @abstractmethod
    async def list_models(self) -> list[ModelInfo]: ...

    async def stream_chat(self, request: ChatRequest) -> AsyncIterator[str]:
        """Safe default: adapters without streaming yield the complete answer once."""

        response = await self.chat(request)
        yield response.text

    async def test(self) -> ProbeResult:
        return ProbeResult(provider=self.id, ok=True, message="configured")

    async def close(self) -> None:
        return None
