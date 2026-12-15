"""Google Gemini generateContent adapter."""

from __future__ import annotations

from typing import Any
from urllib.parse import quote

from py_core.ai.adapters.base import HttpProvider
from py_core.ai.types import ChatRequest, ChatResponse, Message, Role, Usage
from py_core.errors import AppError, ErrorCode


def _message_parts(message: Message) -> list[dict[str, Any]]:
    parts: list[dict[str, Any]] = []
    if message.content:
        parts.append({"text": message.content})
    parts.extend(
        {
            "inlineData": {
                "mimeType": image.mime,
                "data": image.data_base64,
            }
        }
        for image in message.images
    )
    if not parts:
        parts.append({"text": message.content})
    return parts


class GeminiProvider(HttpProvider):
    def _default_headers(self) -> dict[str, str]:
        headers = {"content-type": "application/json"}
        if self._api_key:
            headers["x-goog-api-key"] = self._api_key
        return headers

    async def chat(self, request: ChatRequest) -> ChatResponse:
        self._require_api_key()
        model = self._require_model(request)
        system_parts = [
            message.content for message in request.messages if message.role == Role.SYSTEM
        ]
        contents = [
            {
                "role": "model" if message.role == Role.ASSISTANT else "user",
                "parts": _message_parts(message),
            }
            for message in request.messages
            if message.role != Role.SYSTEM
        ]
        payload: dict[str, Any] = {"contents": contents}
        if system_parts:
            payload["systemInstruction"] = {"parts": [{"text": "\n\n".join(system_parts)}]}
        generation: dict[str, Any] = {}
        if request.temperature is not None:
            generation["temperature"] = request.temperature
        if request.max_tokens is not None:
            generation["maxOutputTokens"] = request.max_tokens
        if generation:
            payload["generationConfig"] = generation

        path = f"/v1beta/models/{quote(model, safe='')}:generateContent"
        data = await self._request("POST", path, json=payload)
        candidates_raw = data.get("candidates")
        candidates: list[Any] = candidates_raw if isinstance(candidates_raw, list) else []
        if not candidates:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                f"{self.id} returned no candidates",
                details={"provider": self.id},
            )
        candidate_raw = candidates[0]
        candidate: dict[str, Any] = candidate_raw if isinstance(candidate_raw, dict) else {}
        content_raw = candidate.get("content")
        content: dict[str, Any] = content_raw if isinstance(content_raw, dict) else {}
        parts_raw = content.get("parts")
        parts: list[Any] = parts_raw if isinstance(parts_raw, list) else []
        text = "".join(
            part.get("text", "")
            for part in parts
            if isinstance(part, dict) and isinstance(part.get("text"), str)
        )
        if not text:
            raise AppError(
                ErrorCode.AI_INVALID_RESPONSE,
                f"{self.id} returned no text",
                details={"provider": self.id},
            )
        usage_raw = data.get("usageMetadata")
        usage: dict[str, Any] = usage_raw if isinstance(usage_raw, dict) else {}
        input_tokens = int(usage.get("promptTokenCount") or 0)
        output_tokens = int(usage.get("candidatesTokenCount") or 0)
        return ChatResponse(
            provider=self.id,
            model=model,
            text=text,
            usage=Usage(
                input_tokens=input_tokens,
                output_tokens=output_tokens,
                total_tokens=int(usage.get("totalTokenCount") or input_tokens + output_tokens),
            ),
            finish_reason=candidate.get("finishReason"),
        )
