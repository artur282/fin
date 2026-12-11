import io
import json

import pytest

from py_core.mcp.registry import ToolError, ToolRegistry, ToolSpec
from py_core.mcp.stdio import handle_message, serve_stdio


def build_registry() -> ToolRegistry:
    registry = ToolRegistry(name="test-server", version="9.9")
    registry.register(
        ToolSpec(
            name="echo",
            description="Echo text",
            input_schema={
                "type": "object",
                "properties": {"text": {"type": "string"}},
                "required": ["text"],
            },
        ),
        lambda arguments: {"echo": arguments["text"]},
    )
    registry.register(
        ToolSpec(
            name="set_note",
            description="Change state",
            input_schema={"type": "object", "properties": {"note": {"type": "string"}}},
            read_only=False,
        ),
        lambda arguments: {"note": arguments.get("note", "")},
    )
    return registry


def test_tool_spec_validation() -> None:
    with pytest.raises(ValueError, match="tool name"):
        ToolSpec(name="bad name", description="x", input_schema={"type": "object"})
    with pytest.raises(ValueError, match="description"):
        ToolSpec(name="ok", description=" ", input_schema={"type": "object"})
    with pytest.raises(ValueError, match="object"):
        ToolSpec(name="ok", description="x", input_schema={"type": "string"})


def test_specs_include_examples() -> None:
    registry = ToolRegistry()
    examples = [{"text": "hello"}]
    registry.register(
        ToolSpec(
            name="echo",
            description="Echo text",
            input_schema={"type": "object"},
            examples=examples,
        ),
        lambda arguments: arguments,
    )

    spec = registry.specs()[0]
    assert spec["examples"] == examples
    assert spec["inputSchema"]["type"] == "object"


def test_duplicate_tool_is_rejected() -> None:
    registry = ToolRegistry()
    spec = ToolSpec(name="echo", description="x", input_schema={"type": "object"})
    registry.register(spec, lambda arguments: {})
    with pytest.raises(ValueError, match="already registered"):
        registry.register(spec, lambda arguments: {})


def test_initialize_and_list() -> None:
    registry = build_registry()
    init = handle_message(
        registry, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}}
    )
    assert init is not None
    assert init["result"]["serverInfo"] == {"name": "test-server", "version": "9.9"}
    listed = handle_message(registry, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
    assert listed is not None
    assert [tool["name"] for tool in listed["result"]["tools"]] == ["echo", "set_note"]


def test_call_read_only_tool() -> None:
    registry = build_registry()
    response = handle_message(
        registry,
        {
            "jsonrpc": "2.0",
            "id": 1,
            "method": "tools/call",
            "params": {"name": "echo", "arguments": {"text": "hi"}},
        },
    )
    assert response is not None
    assert response["result"]["isError"] is False
    assert json.loads(response["result"]["content"][0]["text"]) == {"echo": "hi"}


def test_write_tool_requires_allow_write() -> None:
    registry = build_registry()
    request = {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "tools/call",
        "params": {"name": "set_note", "arguments": {"note": "x"}},
    }
    denied = handle_message(registry, request)
    assert denied is not None
    assert denied["result"]["isError"] is True
    assert "write_not_allowed" in denied["result"]["content"][0]["text"]

    allowed = handle_message(registry, request, allow_write=True)
    assert allowed is not None
    assert allowed["result"]["isError"] is False


def test_unknown_tool_and_method() -> None:
    registry = build_registry()
    unknown_tool = handle_message(
        registry,
        {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "nope"}},
    )
    assert unknown_tool is not None
    assert unknown_tool["result"]["isError"] is True
    unknown_method = handle_message(registry, {"jsonrpc": "2.0", "id": 2, "method": "nope"})
    assert unknown_method is not None
    assert unknown_method["error"]["code"] == -32601


def test_notification_has_no_response() -> None:
    registry = build_registry()
    assert (
        handle_message(registry, {"jsonrpc": "2.0", "method": "notifications/initialized"}) is None
    )


def test_serve_stdio_stream() -> None:
    registry = build_registry()
    lines = [
        json.dumps({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}}),
        json.dumps(
            {
                "jsonrpc": "2.0",
                "id": 2,
                "method": "tools/call",
                "params": {"name": "echo", "arguments": {"text": "hi"}},
            }
        ),
        "{not json",
    ]
    output = io.StringIO()
    serve_stdio(registry, stdin=io.StringIO("\n".join(lines) + "\n"), stdout=output)
    responses = [json.loads(line) for line in output.getvalue().splitlines()]
    assert responses[0]["id"] == 1
    assert responses[1]["result"]["isError"] is False
    assert responses[2]["error"]["code"] == -32700


def test_tool_error_is_mapped() -> None:
    registry = ToolRegistry()
    registry.register(
        ToolSpec(name="boom", description="x", input_schema={"type": "object"}),
        lambda arguments: (_ for _ in ()).throw(ValueError("bad")),
    )
    with pytest.raises(ToolError) as info:
        registry.call("boom", {})
    assert info.value.code == "tool_failed"
