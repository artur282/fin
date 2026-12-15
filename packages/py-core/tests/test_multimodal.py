"""Minimal multimodal chat: image attachments, adapters and deterministic mock OCR."""

from __future__ import annotations

import json

import httpx
import pytest
from pydantic import ValidationError

from py_core.ai.adapters.anthropic import AnthropicProvider
from py_core.ai.adapters.gemini import GeminiProvider
from py_core.ai.adapters.mock import MockProvider
from py_core.ai.adapters.openai_compatible import OpenAICompatibleProvider
from py_core.ai.registry import ProviderRegistry
from py_core.ai.types import ChatRequest, ImageAttachment, Message, Role
from py_core.config import AppConfig
from py_core.keyring import MemorySecretStore
from tests.helpers import make_client, make_config

IMAGE = ImageAttachment(mime="image/png", data_base64="iVBORw0KGgo=")
OCR_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "required": ["merchant", "date", "amount_minor", "currency"],
    "properties": {
        "merchant": {"type": "string"},
        "date": {"type": "string"},
        "amount_minor": {"type": "integer"},
        "currency": {"type": "string"},
    },
}


def _explanation_choice() -> dict[str, object]:
    return {"choices": [{"message": {"content": "a receipt"}, "finish_reason": "stop"}]}


def test_image_attachment_accepts_supported_mimes_and_rejects_others() -> None:
    for mime in ("image/jpeg", "image/png", "image/webp"):
        assert ImageAttachment(mime=mime, data_base64="AAAA").mime == mime
    with pytest.raises(ValidationError):
        ImageAttachment(mime="image/gif", data_base64="AAAA")


async def test_openai_compatible_serializes_images_as_content_parts() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        payload = json.loads(request.content)
        assert payload["messages"] == [
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": "read this"},
                    {
                        "type": "image_url",
                        "image_url": {"url": "data:image/png;base64,iVBORw0KGgo="},
                    },
                ],
            }
        ]
        return httpx.Response(200, json=_explanation_choice())

    client = make_client(handler)
    provider = OpenAICompatibleProvider(make_config(), "test-key", client=client)
    response = await provider.chat(
        ChatRequest(
            model="test-model",
            messages=[
                Message(role=Role.USER, content="read this", images=[IMAGE]),
            ],
        )
    )
    assert response.text == "a receipt"
    await client.aclose()


async def test_anthropic_serializes_images_as_base64_blocks() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        payload = json.loads(request.content)
        assert payload["messages"] == [
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": "read this"},
                    {
                        "type": "image",
                        "source": {
                            "type": "base64",
                            "media_type": "image/png",
                            "data": "iVBORw0KGgo=",
                        },
                    },
                ],
            }
        ]
        return httpx.Response(
            200,
            json={
                "model": "test-model",
                "content": [{"type": "text", "text": "a receipt"}],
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
            messages=[
                Message(role=Role.SYSTEM, content="be brief"),
                Message(role=Role.USER, content="read this", images=[IMAGE]),
            ],
        )
    )
    assert response.text == "a receipt"
    await client.aclose()


async def test_gemini_serializes_images_as_inline_data_parts() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        payload = json.loads(request.content)
        assert payload["contents"] == [
            {
                "role": "user",
                "parts": [
                    {"text": "read this"},
                    {
                        "inlineData": {
                            "mimeType": "image/png",
                            "data": "iVBORw0KGgo=",
                        }
                    },
                ],
            }
        ]
        return httpx.Response(
            200,
            json={
                "candidates": [
                    {
                        "content": {"parts": [{"text": "a receipt"}]},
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
                Message(role=Role.USER, content="read this", images=[IMAGE]),
            ],
        )
    )
    assert response.text == "a receipt"
    await client.aclose()


async def test_mock_provider_returns_deterministic_ocr_json_for_images() -> None:
    provider = MockProvider()
    response = await provider.chat(
        ChatRequest(
            model="mock-1",
            messages=[Message(role=Role.USER, content="extract", images=[IMAGE])],
            response_schema=OCR_SCHEMA,
        )
    )
    assert json.loads(response.text) == {
        "merchant": "Mock Merchant",
        "date": "2026-01-15",
        "amount_minor": 1250,
        "currency": "EUR",
    }
    assert provider.requests[0].messages[0].images == [IMAGE]
    assert response.usage.input_tokens > 0
    assert response.usage.output_tokens > 0

    again = await provider.chat(
        ChatRequest(
            model="mock-1",
            messages=[Message(role=Role.USER, content="extract", images=[IMAGE])],
            response_schema=OCR_SCHEMA,
        )
    )
    assert again.text == response.text


async def test_mock_provider_returns_ocr_json_for_receipt_schema_without_images() -> None:
    provider = MockProvider()
    response = await provider.chat(
        ChatRequest(
            model="mock-1",
            messages=[Message(role=Role.USER, content="extract")],
            response_schema=OCR_SCHEMA,
        )
    )
    assert json.loads(response.text)["merchant"] == "Mock Merchant"


async def test_mock_provider_lists_vision_capability() -> None:
    models = await MockProvider().list_models()
    assert models[0].id == "mock-1"
    assert "vision" in models[0].capabilities


async def test_registry_passes_multimodal_messages_to_mock() -> None:
    registry = ProviderRegistry(AppConfig(), MemorySecretStore())
    try:
        response = await registry.chat(
            [Message(role=Role.USER, content="extract", images=[IMAGE])],
            provider="mock",
            response_schema=OCR_SCHEMA,
        )
    finally:
        await registry.close()
    assert json.loads(response.text)["currency"] == "EUR"
    assert response.provider == "mock"
