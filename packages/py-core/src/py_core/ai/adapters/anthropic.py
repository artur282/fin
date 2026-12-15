"""Anthropic Messages API adapter."""

from __future__ import annotations

from typing import Any

from py_core.ai.adapters.base import HttpProvider
from py_core.ai.types import ChatRequest, ChatResponse, Message, Role, Usage
from py_core.errors import AppError, ErrorCode


def _message_content(message: Message) -> str | list[dict[str, Any]]:
    if not message.images:
        return message.content
    blocks: list[dict[str, Any]] = []
    if message.content:
        blocks.append({"type": "text", "text": message.content})
    blocks.extend(
        {
            "type": "image",
            "source": {
                "type": "base64",
                "media_type": image.mime,
                "data": image.data_base64,
            },
        }
        for image in message.images
    )
    return blocks


class AnthropicProvider(HttpProvider):
    def _default_headers(self) -> dict[str, str]:
        headers = {
            "content-type": "application/json",
            "anthropic-version": "2023-06-01",
        }
        if self._api_key:
            headers["x-api-key"] = self._api_key
        return headers

    async def chat(self, request: ChatRequest) -> ChatResponse:
        self._require_api_key()
        model = self._require_model(request)
        system_parts = [
            message.content for message in request.messages if message.role == Role.SYSTEM
        ]
        conversation = [
            {
                "role": "assistant" if message.role == Role.ASSISTANT else "user",
                "content": _message_content(message),
            }
            for message in request.messages
            if message.role != Role.SYSTEM
        ]
        payload: dict[str, Any] = {
            "model": model,
            "max_tokens": request.max_tokens or 1024,
            "messages": conversation,
        }
        if system_parts:
            payload["system"] = "\n\n".join(system_parts)
        if request.temperature is not None:
            payload["temperature"] = request.temperature

        data = await self._request("POST", "/v1/messages", json=payload)
        blocks_raw = data.get("content")
        blocks: list[Any] = blocks_raw if isinstance(blocks_raw, list) else []
        text = "".join(
            block.get("text", "")
            for block in blocks
            if isinstance(block, dict) and block.get("type") == "text"
        )
        if not text:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                f"{self.id} returned no text",
                details={"provider": self.id},
            )
        usage_raw = data.get("usage")
        usage: dict[str, Any] = usage_raw if isinstance(usage_raw, dict) else {}
        input_tokens = int(usage.get("input_tokens") or 0)
        output_tokens = int(usage.get("output_tokens") or 0)
        return ChatResponse(
            provider=self.id,
            model=str(data.get("model") or model),
            text=text,
            usage=Usage(
                input_tokens=input_tokens,
                output_tokens=output_tokens,
                total_tokens=input_tokens + output_tokens,
            ),
            finish_reason=data.get("stop_reason"),
        )
