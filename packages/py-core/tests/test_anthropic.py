import json

import httpx
import pytest

from py_core.ai.adapters.anthropic import AnthropicProvider
from py_core.ai.types import ChatRequest, Message, Role
from py_core.errors import AppError, ErrorCode
from tests.helpers import make_client, make_config


async def test_anthropic_uses_messages_api() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1/messages"
        assert request.headers["x-api-key"] == "test-key"
        assert request.headers["anthropic-version"] == "2023-06-01"
        payload = json.loads(request.content)
        assert payload["model"] == "test-model"
        assert payload["system"] == "be brief"
        assert payload["max_tokens"] == 64
        return httpx.Response(
            200,
            json={
                "model": "test-model",
                "content": [{"type": "text", "text": "hello"}],
                "stop_reason": "end_turn",
                "usage": {"input_tokens": 4, "output_tokens": 2},
            },
        )

    client = make_client(handler)
    provider = AnthropicProvider(
        make_config(
            provider_id="anthropic", provider_type="anthropic", base_url="https://api.anthropic.com"
        ),
        "test-key",
        client=client,
    )
    response = await provider.chat(
        ChatRequest(
            model="test-model",
            max_tokens=64,
            messages=[
                Message(role=Role.SYSTEM, content="be brief"),
                Message(role=Role.USER, content="hi"),
            ],
        )
    )
    assert response.text == "hello"
    assert response.usage.total_tokens == 6
    await client.aclose()


async def test_anthropic_empty_content_is_invalid() -> None:
    client = make_client(lambda request: httpx.Response(200, json={"content": []}))
    provider = AnthropicProvider(
        make_config(
            provider_id="anthropic", provider_type="anthropic", base_url="https://api.anthropic.com"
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
