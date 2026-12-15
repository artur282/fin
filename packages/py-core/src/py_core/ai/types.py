"""Normalized AI request and response types."""

from __future__ import annotations

from enum import StrEnum
from typing import Any

from pydantic import BaseModel, Field


class Role(StrEnum):
    SYSTEM = "system"
    USER = "user"
    ASSISTANT = "assistant"
    TOOL = "tool"


class Message(BaseModel):
    role: Role
    content: str
    name: str | None = None


class Usage(BaseModel):
    input_tokens: int = 0
    output_tokens: int = 0
    total_tokens: int = 0


class ChatRequest(BaseModel):
    model: str = ""
    messages: list[Message]
    temperature: float | None = Field(default=None, ge=0, le=2)
    max_tokens: int | None = Field(default=None, gt=0)
    response_schema: dict[str, Any] | None = None


class ChatResponse(BaseModel):
    provider: str
    model: str
    text: str
    usage: Usage = Field(default_factory=Usage)
    estimated_cost_micros: int = 0
    finish_reason: str | None = None


class ModelInfo(BaseModel):
    id: str
    provider: str
    context_window: int | None = None
    capabilities: list[str] = Field(default_factory=list)
    verified: bool = True
