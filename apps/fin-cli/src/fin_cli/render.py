"""Output helpers: stable JSON for scripts, Rich tables and messages for humans."""

from __future__ import annotations

import json
from collections.abc import Iterable, Sequence
from typing import Any

import typer
from rich.console import Console
from rich.table import Table
from rich.text import Text

_console = Console(highlight=False)
_error_console = Console(stderr=True, highlight=False, soft_wrap=True)


def emit_json(payload: Any) -> None:
    """Print the raw API payload; stable for scripts and never styled."""

    typer.echo(json.dumps(payload, indent=2, ensure_ascii=False, default=str))


def emit_json_error(
    *,
    message: str,
    exit_code: int,
    code: str | None = None,
    status: int | None = None,
    request_id: str | None = None,
    details: dict[str, Any] | None = None,
) -> None:
    """Print the machine-readable error envelope used by --json."""

    emit_json(
        {
            "error": {
                "message": message,
                "code": code,
                "status": status,
                "request_id": request_id,
                "details": details,
                "exit_code": exit_code,
            }
        }
    )


def print_error(message: str) -> None:
    """Print a short error to stderr, without Rich markup in the message."""

    _error_console.print(Text.assemble(("Error: ", "bold red"), message))


def format_amount(amount_minor: int) -> str:
    """Format minor units as a signed decimal grouped with spaces: 1 234.56."""

    sign = "-" if amount_minor < 0 else ""
    units, cents = divmod(abs(amount_minor), 100)
    grouped = f"{units:,}".replace(",", " ")
    return f"{sign}{grouped}.{cents:02d}"


def format_money(amount_minor: int, currency: str) -> str:
    """Format minor units with their currency: 1 234.56 EUR."""

    return f"{format_amount(amount_minor)} {currency}".strip()


def render_table(title: str, columns: Sequence[str], rows: Iterable[Sequence[str]]) -> None:
    """Render a plain Rich table. Cells are Text so data never becomes markup."""

    table = Table(title=title)
    for column in columns:
        table.add_column(column)
    for row in rows:
        table.add_row(*(Text(str(cell)) for cell in row))
    _console.print(table)


def render_summary(entries: Iterable[tuple[str, str]], *, title: str | None = None) -> None:
    """Render label/value pairs, right-aligning the values."""

    table = Table(title=title, show_header=False)
    table.add_column(style="bold")
    table.add_column(justify="right")
    for label, value in entries:
        table.add_row(Text(label), Text(value))
    _console.print(table)
