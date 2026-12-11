"""CLI command registration. The command worker replaces this module."""

from __future__ import annotations

import typer


def register(app: typer.Typer) -> None:
    """Register every command on the root app."""
