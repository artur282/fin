# py-core

Shared platform core for the Portfolio 2027 applications. It is a small, typed, provider-agnostic layer that every Python product can use without locking the product to a single AI vendor.

## What it provides

- A JSON configuration model with a built-in catalog of providers: OpenAI, Anthropic, Gemini, OpenRouter, Groq, DeepSeek, Mistral, Together, OpenCode, Ollama and LM Studio.
- An async provider registry with lazy adapters and a deterministic mock provider.
- OpenAI-compatible, Anthropic Messages and Gemini generateContent adapters.
- Secret-store interfaces: in-memory, environment and optional OS keyring. Keys are never written to configuration files.
- A typed error envelope shared by the API, CLI and MCP surfaces.
- A minimal MCP stdio server: initialize, tools/list, tools/call, ping, newline-delimited JSON-RPC and a read-only-by-default write guard.
- A Typer CLI kit: providers list/test, models, chat, config, version and a demo MCP server.
- Money as integer minor units, UUIDv7, UTC timestamps and JSON logging with secret redaction.

## Install

From this directory:

    uv venv --python 3.12
    uv pip install -e ".[dev]"

The optional keyring integration is separate:

    uv pip install -e ".[keyring]"

## Demo without an API key

    uv run py-core models
    uv run py-core chat "hola" --provider mock
    uv run py-core providers list
    uv run py-core providers test mock

The mock provider is deterministic and needs no network. It is the default in a fresh configuration.

## Configuration

The default path is `~/.config/py-core/config.json` (or `PY_CORE_CONFIG`). A minimal file:

    {
      "default_provider": "openai",
      "default_model": "gpt-4.1-mini",
      "providers": {
        "openai": {
          "id": "openai",
          "type": "openai-compatible",
          "base_url": "https://api.openai.com/v1",
          "api_key_env": "OPENAI_API_KEY",
          "models": ["gpt-4.1-mini"]
        }
      }
    }

The key is read from the OS keyring first, then from the provider's `api_key_env`. The configuration file never contains the secret. `providers test <id>` reports whether a provider is configured without printing the key.

## CLI

    py-core version
    py-core config --json
    py-core models --provider openai
    py-core chat "explain this error" --provider mock --json
    py-core providers list --json
    py-core providers test mock
    py-core mcp

Exit codes follow the portfolio convention: `0` success, `2` invalid input, `3` AI unavailable, `4` blocked/risk, `5` network/server.

## MCP

`py-core mcp` serves a tiny MCP stdio server with an `echo` tool. The kit is reusable by the products:

    from py_core.mcp import ToolRegistry, ToolSpec, serve_stdio

    registry = ToolRegistry(name="my-app", version="0.1.0")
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
    serve_stdio(registry)

Write tools are blocked unless the server starts with `--allow-write`; each product must add its own confirmation UX on top.

## Development

    uv run ruff check .
    uv run ruff format --check .
    uv run mypy src
    uv run pytest -q

Tests use an injected `httpx.MockTransport`; they never call a live provider.

## Security and privacy

- No API keys in this repository, configuration files, logs or test fixtures.
- The keyring store is optional; the environment store is read-only by design.
- Logs redact bearer tokens and common key/value secret shapes.
- The MCP server writes diagnostics to stderr so stdout stays valid JSON-RPC.

## Limitations

- Streaming is exposed as a provider interface default that yields the complete answer; real SSE streaming is a later adapter milestone.
- The built-in model catalog is a starting point, not a live registry. Unknown models can be configured and are allowed.
- The package is vendored in Fin and RentaSegura during the bootstrap. It will be published as a versioned package when the first product milestone lands.

## License

MIT.