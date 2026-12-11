"""Typer entry point. Commands are registered from fin_cli.commands."""

from __future__ import annotations

import typer

from fin_cli.context import build_context

app = typer.Typer(
    name="fin",
    help="Fin CLI: accounts, transactions, subscriptions, reports and MCP.",
    no_args_is_help=True,
    add_completion=False,
)


@app.callback()
def main(
    ctx: typer.Context,
    json_output: bool = typer.Option(False, "--json", help="Print the raw API JSON for scripts."),
    api_url: str | None = typer.Option(
        None, "--api-url", help="Fin API base URL. Defaults to the saved or local URL."
    ),
    no_ai: bool = typer.Option(
        False, "--no-ai", help="Never call an AI provider (the deterministic core still works)."
    ),
    provider: str | None = typer.Option(None, "--provider", help="AI provider name."),
    model: str | None = typer.Option(None, "--model", help="AI model name."),
) -> None:
    ctx.obj = build_context(
        api_url=api_url,
        json_output=json_output,
        no_ai=no_ai,
        provider=provider,
        model=model,
    )


from fin_cli.commands import register  # noqa: E402

register(app)


if __name__ == "__main__":
    app()
