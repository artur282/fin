"""Newline-delimited JSON-RPC over stdio, enough for the MCP tools surface."""

from __future__ import annotations

import json
import sys
from typing import Any, TextIO

from py_core.mcp.registry import ToolError, ToolRegistry

PROTOCOL_VERSION = "2024-11-05"


def _error(request_id: Any, code: int, message: str) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": request_id, "error": {"code": code, "message": message}}


def _result(request_id: Any, result: dict[str, Any]) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": request_id, "result": result}


def handle_message(
    registry: ToolRegistry,
    message: Any,
    *,
    allow_write: bool = False,
    server_name: str | None = None,
) -> dict[str, Any] | None:
    if not isinstance(message, dict):
        return _error(None, -32600, "invalid request")
    request_id = message.get("id")
    method = message.get("method")
    if message.get("jsonrpc") != "2.0" or not isinstance(method, str):
        return _error(request_id, -32600, "invalid request")

    if method == "notifications/initialized":
        return None

    if method == "initialize":
        return _result(
            request_id,
            {
                "protocolVersion": PROTOCOL_VERSION,
                "capabilities": {"tools": {}},
                "serverInfo": {
                    "name": server_name or registry.name,
                    "version": registry.version,
                },
            },
        )

    if method == "ping":
        return _result(request_id, {})

    if method == "tools/list":
        return _result(request_id, {"tools": registry.specs()})

    if method == "tools/call":
        params = message.get("params")
        if not isinstance(params, dict) or not isinstance(params.get("name"), str):
            return _error(request_id, -32602, "tools/call requires params.name")
        arguments = params.get("arguments")
        if arguments is not None and not isinstance(arguments, dict):
            return _error(request_id, -32602, "params.arguments must be an object")
        try:
            result = registry.call(params["name"], arguments, allow_write=allow_write)
        except ToolError as exc:
            return _result(
                request_id,
                {
                    "content": [{"type": "text", "text": f"{exc.code}: {exc.message}"}],
                    "isError": True,
                },
            )
        return _result(
            request_id,
            {
                "content": [
                    {"type": "text", "text": json.dumps(result, ensure_ascii=False, default=str)}
                ],
                "isError": False,
            },
        )

    return _error(request_id, -32601, f"method not found: {method}")


def serve_stdio(
    registry: ToolRegistry,
    *,
    stdin: TextIO | None = None,
    stdout: TextIO | None = None,
    allow_write: bool = False,
    server_name: str | None = None,
) -> None:
    """Serve until EOF. Diagnostics go to stderr so stdout stays valid JSON-RPC."""

    input_stream = stdin or sys.stdin
    output_stream = stdout or sys.stdout
    for raw_line in input_stream:
        line = raw_line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except json.JSONDecodeError:
            response: dict[str, Any] | None = _error(None, -32700, "parse error")
        else:
            response = handle_message(
                registry, message, allow_write=allow_write, server_name=server_name
            )
        if response is not None:
            output_stream.write(json.dumps(response, ensure_ascii=False) + "\n")
            output_stream.flush()
