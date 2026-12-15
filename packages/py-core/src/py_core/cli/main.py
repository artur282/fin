"""The py-core demo CLI: providers, models, chat, config, MCP and version."""

from __future__ import annotations

import asyncio
import json
import os
from pathlib import Path
from typing import Any, NoReturn

import typer
from rich.console import Console
from rich.table import Table

from py_core import __version__
from py_core.ai.registry import ProviderRegistry
from py_core.ai.types import Message, Role
from py_core.config import AppConfig
from py_core.errors import AppError
from py_core.mcp.registry import ToolRegistry, ToolSpec
from py_core.mcp.stdio import serve_stdio

app = typer.Typer(
    help="Shared platform core: providers, models, chat and MCP.",
    no_args_is_help=True,
    add_completion=False,
)
providers_app = typer.Typer(help="List and test AI providers.", no_args_is_help=True)
app.add_typer(providers_app, name="providers")

console = Console()
_JSON = typer.Option(False, "--json", help="Emit machine-readable JSON.")
_CONFIG = typer.Option(None, "--config", help="Path to the JSON configuration file.")
_PROVIDER = typer.Option(None, "--provider", "-p", help="Provider id, for example mock or openai.")
_MODEL = typer.Option(None, "--model", "-m", help="Model id.")


def _registry(config_path: Path | None) -> ProviderRegistry:
    return ProviderRegistry(AppConfig.load(config_path))


def _emit_json(payload: Any) -> None:
    typer.echo(json.dumps(payload, ensure_ascii=False, indent=2, default=str))


def _fail(exc: AppError, as_json: bool) -> NoReturn:
    if as_json:
        _emit_json(exc.to_dict())
    else:
        typer.echo(f"error: {exc.message}", err=True)
    raise typer.Exit(exc.exit_code)


def _models_for(config: AppConfig, provider: str | None) -> list[dict[str, Any]]:
    if provider:
        entry = config.provider(provider)
        return [
            {"id": model, "provider": provider, "capabilities": entry.capabilities}
            for model in entry.models
        ]
    result: list[dict[str, Any]] = [
        {"id": "mock-1", "provider": "mock", "capabilities": ["chat", "vision"]}
    ]
    for provider_id, entry in sorted(config.merged_providers().items()):
        if provider_id == "mock":
            continue
        result.extend(
            {"id": model, "provider": provider_id, "capabilities": entry.capabilities}
            for model in entry.models
        )
    return result


@app.command()
def version(as_json: bool = _JSON) -> None:
    """Print the core version."""

    if as_json:
        _emit_json({"name": "py-core", "version": __version__})
    else:
        typer.echo(f"py-core {__version__}")


@app.command()
def models(
    provider: str | None = _PROVIDER,
    as_json: bool = _JSON,
    config_path: Path | None = _CONFIG,
) -> None:
    """List known models without calling a provider."""

    try:
        config = AppConfig.load(config_path)
        entries = _models_for(config, provider)
    except AppError as exc:
        _fail(exc, as_json)
    if as_json:
        _emit_json(entries)
        return
    table = Table(title="Models")
    table.add_column("Provider")
    table.add_column("Model")
    table.add_column("Capabilities")
    for entry in entries:
        table.add_row(entry["provider"], entry["id"], ", ".join(entry["capabilities"]))
    console.print(table)


@app.command()
def chat(
    prompt: str = typer.Argument(..., help="Message to send."),
    provider: str | None = _PROVIDER,
    model: str | None = _MODEL,
    system: str | None = typer.Option(None, "--system", help="Optional system prompt."),
    as_json: bool = _JSON,
    config_path: Path | None = _CONFIG,
) -> None:
    """Send one message to a provider. The mock provider needs no key."""

    messages: list[Message] = []
    if system:
        messages.append(Message(role=Role.SYSTEM, content=system))
    messages.append(Message(role=Role.USER, content=prompt))

    async def run() -> dict[str, Any]:
        registry = _registry(config_path)
        try:
            response = await registry.chat(messages, provider=provider, model=model)
            return response.model_dump()
        finally:
            await registry.close()

    try:
        payload = asyncio.run(run())
    except AppError as exc:
        _fail(exc, as_json)
    if as_json:
        _emit_json(payload)
    else:
        typer.echo(payload["text"])


@providers_app.command("list")
def providers_list(as_json: bool = _JSON, config_path: Path | None = _CONFIG) -> None:
    """List configured and built-in providers."""

    try:
        registry = _registry(config_path)
        ids = registry.provider_ids()
        entries: list[dict[str, Any]] = []
        for provider_id in ids:
            provider_entry = registry.provider_config(provider_id)
            entries.append(
                {
                    "id": provider_id,
                    "type": "mock" if provider_id == "mock" else provider_entry.type.value,
                    "base_url": provider_entry.base_url,
                    "models": provider_entry.models,
                    "api_key_env": provider_entry.api_key_env,
                }
            )
    except AppError as exc:
        _fail(exc, as_json)
    if as_json:
        _emit_json(entries)
        return
    table = Table(title="Providers")
    table.add_column("ID")
    table.add_column("Type")
    table.add_column("Base URL")
    table.add_column("Key env")
    for row in entries:
        table.add_row(row["id"], row["type"], row["base_url"], row["api_key_env"] or "-")
    console.print(table)


@providers_app.command("test")
def providers_test(
    provider: str = typer.Argument(..., help="Provider id."),
    as_json: bool = _JSON,
    config_path: Path | None = _CONFIG,
) -> None:
    """Check that a provider is configured. It never prints the key."""

    async def run() -> dict[str, Any]:
        registry = _registry(config_path)
        try:
            result = await registry.probe(provider)
            return result.model_dump()
        finally:
            await registry.close()

    try:
        payload = asyncio.run(run())
    except AppError as exc:
        _fail(exc, as_json)
    if as_json:
        _emit_json(payload)
    else:
        state = "ok" if payload["ok"] else "not ready"
        typer.echo(f"{payload['provider']}: {state} - {payload['message']}")
    if not payload["ok"]:
        raise typer.Exit(3)


@app.command()
def config(as_json: bool = _JSON, config_path: Path | None = _CONFIG) -> None:
    """Show the effective configuration path and provider ids."""

    try:
        loaded = AppConfig.load(config_path)
    except AppError as exc:
        _fail(exc, as_json)
    config_file = Path(config_path).expanduser() if config_path else AppConfig.default_path()
    provider_names = sorted(loaded.merged_providers())
    payload = {
        "path": str(config_file),
        "exists": config_file.exists(),
        "default_provider": loaded.default_provider,
        "default_model": loaded.default_model,
        "providers": provider_names,
    }
    if as_json:
        _emit_json(payload)
        return
    typer.echo(
        f"config: {payload['path']} ({'found' if payload['exists'] else 'not found, defaults'})"
    )
    typer.echo(f"default: {payload['default_provider']} / {payload['default_model']}")
    typer.echo("providers: " + ", ".join(provider_names))


@app.command()
def mcp(
    allow_write: bool = typer.Option(False, "--allow-write", help="Enable state-changing tools."),
) -> None:
    """Serve a tiny MCP stdio server with an echo tool."""

    registry = ToolRegistry(name="py-core", version=__version__)

    def echo(arguments: dict[str, Any]) -> dict[str, Any]:
        return {"echo": arguments.get("text", "")}

    registry.register(
        ToolSpec(
            name="echo",
            description="Return the provided text unchanged.",
            input_schema={
                "type": "object",
                "properties": {"text": {"type": "string"}},
                "required": ["text"],
            },
        ),
        echo,
    )
    serve_stdio(registry, allow_write=allow_write)


def main() -> None:
    if os.environ.get("NO_COLOR") or not console.is_terminal:
        console.no_color = True
    app()


if __name__ == "__main__":
    main()
