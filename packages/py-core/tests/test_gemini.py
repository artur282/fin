import json

import httpx
import pytest

from py_core.ai.adapters.gemini import GeminiProvider
from py_core.ai.types import ChatRequest, Message, Role
from py_core.errors import AppError, ErrorCode
from tests.helpers import make_client, make_config


async def test_gemini_uses_generate_content() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1beta/models/test-model:generateContent"
        assert request.headers["x-goog-api-key"] == "test-key"
        payload = json.loads(request.content)
        assert payload["contents"] == [{"role": "user", "parts": [{"text": "hi"}]}]
        assert payload["systemInstruction"]["parts"][0]["text"] == "be brief"
        return httpx.Response(
            200,
            json={
                "candidates": [
                    {
                        "content": {"parts": [{"text": "hello"}]},
                        "finishReason": "STOP",
                    }
                ],
                "usageMetadata": {
                    "promptTokenCount": 3,
                    "candidatesTokenCount": 2,
                    "totalTokenCount": 5,
                },
            },
        )

    client = make_client(handler)
    provider = GeminiProvider(
        make_config(
            provider_id="gemini",
            provider_type="gemini",
            base_url="https://generativelanguage.googleapis.com",
        ),
        "test-key",
        client=client,
    )
    response = await provider.chat(
        ChatRequest(
            model="test-model",
            messages=[
                Message(role=Role.SYSTEM, content="be brief"),
                Message(role=Role.USER, content="hi"),
            ],
        )
    )
    assert response.text == "hello"
    assert response.usage.total_tokens == 5
    await client.aclose()


async def test_gemini_empty_candidates_is_invalid() -> None:
    client = make_client(lambda request: httpx.Response(200, json={"candidates": []}))
    provider = GeminiProvider(
        make_config(
            provider_id="gemini",
            provider_type="gemini",
            base_url="https://generativelanguage.googleapis.com",
        ),
        "test-key",
        client=client,
    )
    with pytest.raises(AppError) as info:
        await provider.chat(
            ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
        )
    assert info.value.code == ErrorCode.AI_INVALID_RESPONSE
    await client.aclose()
