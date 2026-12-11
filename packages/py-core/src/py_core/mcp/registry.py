"""Tool specifications, registration and the read-only-by-default call guard."""

from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

_NAME_PATTERN = re.compile(r"^[a-zA-Z0-9_-]{1,64}$")
ToolHandler = Callable[[dict[str, Any]], Any]


class ToolError(Exception):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


@dataclass(frozen=True)
class ToolSpec:
    name: str
    description: str
    input_schema: dict[str, Any]
    read_only: bool = True
    examples: list[dict[str, Any]] = field(default_factory=list)

    def __post_init__(self) -> None:
        if not _NAME_PATTERN.match(self.name):
            raise ValueError("tool name must be 1-64 chars of letters, numbers, _ or -")
        if not self.description.strip():
            raise ValueError("tool description is required")
        if self.input_schema.get("type") != "object":
            raise ValueError("tool input_schema must be a JSON Schema object")


@dataclass(frozen=True)
class Tool:
    spec: ToolSpec
    handler: ToolHandler


class ToolRegistry:
    def __init__(self, *, name: str = "app", version: str = "0.1.0") -> None:
        self.name = name
        self.version = version
        self._tools: dict[str, Tool] = {}

    def register(self, spec: ToolSpec, handler: ToolHandler) -> None:
        if spec.name in self._tools:
            raise ValueError(f"tool already registered: {spec.name}")
        self._tools[spec.name] = Tool(spec=spec, handler=handler)

    def specs(self) -> list[dict[str, Any]]:
        return [
            {
                "name": tool.spec.name,
                "description": tool.spec.description,
                "inputSchema": tool.spec.input_schema,
                "examples": tool.spec.examples,
            }
            for tool in self._tools.values()
        ]

    def call(
        self, name: str, arguments: dict[str, Any] | None = None, *, allow_write: bool = False
    ) -> Any:
        tool = self._tools.get(name)
        if tool is None:
            raise ToolError("unknown_tool", f"unknown tool: {name}")
        if not tool.spec.read_only and not allow_write:
            raise ToolError(
                "write_not_allowed",
                f"tool {name} changes state; start the server with --allow-write",
            )
        payload = arguments or {}
        if not isinstance(payload, dict):
            raise ToolError("invalid_arguments", "tool arguments must be a JSON object")
        try:
            return tool.handler(payload)
        except ToolError:
            raise
        except Exception as exc:
            raise ToolError("tool_failed", str(exc)) from exc
