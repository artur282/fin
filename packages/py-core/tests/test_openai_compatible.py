import json

import httpx
import pytest

from py_core.ai.adapters.openai_compatible import OpenAICompatibleProvider
from py_core.ai.types import ChatRequest, Message, Role
from py_core.errors import AppError, ErrorCode
from tests.helpers import make_client, make_config


async def test_chat_sends_request_and_parses_response() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/v1/chat/completions"
        assert request.headers["authorization"] == "Bearer test-key"
        payload = json.loads(request.content)
        assert payload["model"] == "test-model"
        assert payload["messages"] == [{"role": "user", "content": "hi"}]
        return httpx.Response(
            200,
            json={
                "model": "test-model",
                "choices": [{"message": {"content": "hello"}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 2, "completion_tokens": 1, "total_tokens": 3},
            },
        )

    client = make_client(handler)
    provider = OpenAICompatibleProvider(make_config(), "test-key", client=client)
    response = await provider.chat(
        ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
    )
    assert response.text == "hello"
    assert response.provider == "openai"
    assert response.usage.total_tokens == 3
    await client.aclose()


async def test_content_parts_are_joined() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "message": {
                            "content": [
                                {"type": "text", "text": "a"},
                                {"type": "text", "text": "b"},
                            ]
                        }
                    }
                ]
            },
        )

    client = make_client(handler)
    provider = OpenAICompatibleProvider(make_config(), "test-key", client=client)
    response = await provider.chat(
        ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
    )
    assert response.text == "ab"
    await client.aclose()


async def test_missing_key_is_typed() -> None:
    client = make_client(lambda request: httpx.Response(200, json={}))
    provider = OpenAICompatibleProvider(make_config(api_key_env="MISSING_KEY"), None, client=client)
    with pytest.raises(AppError) as info:
        await provider.chat(
            ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
        )
    assert info.value.code == ErrorCode.MISSING_API_KEY
    await client.aclose()


async def test_unauthorized_maps_to_missing_key() -> None:
    client = make_client(lambda request: httpx.Response(401, json={"error": "bad key"}))
    provider = OpenAICompatibleProvider(make_config(), "test-key", client=client)
    with pytest.raises(AppError) as info:
        await provider.chat(
            ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
        )
    assert info.value.code == ErrorCode.MISSING_API_KEY
    await client.aclose()


async def test_rate_limit_is_typed() -> None:
    client = make_client(lambda request: httpx.Response(429, json={"error": "slow down"}))
    provider = OpenAICompatibleProvider(make_config(), "test-key", client=client)
    with pytest.raises(AppError) as info:
        await provider.chat(
            ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
        )
    assert info.value.code == ErrorCode.RATE_LIMITED
    await client.aclose()


async def test_non_json_is_invalid_response() -> None:
    client = make_client(lambda request: httpx.Response(200, content=b"not json"))
    provider = OpenAICompatibleProvider(make_config(), "test-key", client=client)
    with pytest.raises(AppError) as info:
        await provider.chat(
            ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
        )
    assert info.value.code == ErrorCode.AI_INVALID_RESPONSE
    await client.aclose()


async def test_retries_server_errors_once(monkeypatch: pytest.MonkeyPatch) -> None:
    calls = {"count": 0}

    async def no_sleep(_seconds: float) -> None:
        return None

    def handler(request: httpx.Request) -> httpx.Response:
        calls["count"] += 1
        if calls["count"] == 1:
            return httpx.Response(500, json={"error": "temporary"})
        return httpx.Response(200, json={"choices": [{"message": {"content": "ok"}}]})

    monkeypatch.setattr("py_core.ai.adapters.base.asyncio.sleep", no_sleep)
    client = make_client(handler)
    provider = OpenAICompatibleProvider(make_config(max_retries=1), "test-key", client=client)
    response = await provider.chat(
        ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
    )
    assert response.text == "ok"
    assert calls["count"] == 2
    await client.aclose()


async def test_extra_headers_are_sent() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.headers["x-opencode-session"] == "session-123"
        return httpx.Response(
            200,
            json={
                "choices": [{"message": {"content": "ok"}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2},
            },
        )

    client = make_client(handler)
    config = make_config().model_copy(
        update={"extra_headers": {"x-opencode-session": "session-123"}}
    )
    provider = OpenAICompatibleProvider(config, "test-key", client=client)
    response = await provider.chat(
        ChatRequest(model="test-model", messages=[Message(role=Role.USER, content="hi")])
    )
    assert response.text == "ok"
    await client.aclose()
