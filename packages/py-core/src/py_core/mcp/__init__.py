"""Minimal MCP tool registry and stdio server."""

from py_core.mcp.registry import Tool, ToolError, ToolRegistry, ToolSpec
from py_core.mcp.stdio import serve_stdio

__all__ = ["Tool", "ToolError", "ToolRegistry", "ToolSpec", "serve_stdio"]
