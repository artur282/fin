"""OpenAI Chat Completions adapter, also used by Groq, DeepSeek, Ollama and friends."""

from __future__ import annotations

from typing import Any

from py_core.ai.adapters.base import HttpProvider
from py_core.ai.types import ChatRequest, ChatResponse, Message, Usage
from py_core.errors import AppError, ErrorCode


def _message_payload(message: Message) -> dict[str, Any]:
    payload: dict[str, Any] = {"role": message.role.value}
    if message.images:
        content: list[dict[str, Any]] = []
        if message.content:
            content.append({"type": "text", "text": message.content})
        content.extend(
            {
                "type": "image_url",
                "image_url": {"url": f"data:{image.mime};base64,{image.data_base64}"},
            }
            for image in message.images
        )
        payload["content"] = content
    else:
        payload["content"] = message.content
    if message.name:
        payload["name"] = message.name
    return payload


def _extract_text(content: Any, provider: str) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        parts: list[str] = []
        for part in content:
            if isinstance(part, dict) and isinstance(part.get("text"), str):
                parts.append(part["text"])
        if parts:
            return "".join(parts)
    raise AppError(
        ErrorCode.AI_INVALID_RESPONSE,
        f"{provider} returned an empty or malformed message",
        details={"provider": provider},
    )


class OpenAICompatibleProvider(HttpProvider):
    async def chat(self, request: ChatRequest) -> ChatResponse:
        self._require_api_key()
        model = self._require_model(request)
        payload: dict[str, Any] = {
            "model": model,
            "messages": [_message_payload(message) for message in request.messages],
        }
        if request.temperature is not None:
            payload["temperature"] = request.temperature
        if request.max_tokens is not None:
            payload["max_tokens"] = request.max_tokens
        if request.response_schema is not None:
            payload["response_format"] = {
                "type": "json_schema",
                "json_schema": {"name": "response", "schema": request.response_schema},
            }

        data = await self._request("POST", "/chat/completions", json=payload)
        choices_raw = data.get("choices")
        choices: list[Any] = choices_raw if isinstance(choices_raw, list) else []
        if not choices:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                f"{self.id} returned no choices",
                details={"provider": self.id},
            )
        choice_raw = choices[0]
        choice: dict[str, Any] = choice_raw if isinstance(choice_raw, dict) else {}
        message_raw = choice.get("message")
        message: dict[str, Any] = message_raw if isinstance(message_raw, dict) else {}
        text = _extract_text(message.get("content"), self.id)
        usage_raw = data.get("usage")
        usage: dict[str, Any] = usage_raw if isinstance(usage_raw, dict) else {}
        return ChatResponse(
            provider=self.id,
            model=str(data.get("model") or model),
            text=text,
            usage=Usage(
                input_tokens=int(usage.get("prompt_tokens") or 0),
                output_tokens=int(usage.get("completion_tokens") or 0),
                total_tokens=int(usage.get("total_tokens") or 0),
            ),
            finish_reason=choice.get("finish_reason"),
        )
