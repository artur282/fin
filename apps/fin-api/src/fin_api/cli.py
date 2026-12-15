"""Command line entrypoint: serve, migrate and seed the Fin API."""

from __future__ import annotations

import asyncio
from pathlib import Path

import typer
import uvicorn
from alembic import command
from alembic.config import Config
from py_core.errors import AppError

from fin_api.config import Settings, get_settings
from fin_api.seed import seed_demo_data
from fin_api.services.key_rotation import rotate_master_key_from_env

app = typer.Typer(help="Fin API commands.", no_args_is_help=True)


def _alembic_config(settings: Settings) -> Config:
    """Work from a source checkout or a non-editable wheel install."""

    package_dir = Path(__file__).resolve().parent
    ini = Path(__file__).resolve().parents[2] / "alembic.ini"
    config = Config(str(ini)) if ini.exists() else Config()
    config.set_main_option("script_location", str(package_dir / "alembic"))
    config.set_main_option("sqlalchemy.url", settings.database_url)
    return config


@app.command()
def serve(
    host: str = typer.Option("127.0.0.1", envvar="FIN_HOST"),
    port: int = typer.Option(8000, envvar="FIN_PORT"),
    reload: bool = typer.Option(False, "--reload"),
) -> None:
    """Run the API with uvicorn."""

    uvicorn.run("fin_api.main:app", host=host, port=port, reload=reload)


@app.command()
def migrate() -> None:
    """Apply pending database migrations."""

    settings = get_settings()
    command.upgrade(_alembic_config(settings), "head")
    typer.echo("database is up to date")


@app.command()
def rotate_master_key(
    old_env: str = typer.Option(
        "FIN_MASTER_KEY",
        "--old-env",
        help="Environment variable holding the current key (default FIN_MASTER_KEY).",
    ),
    new_env: str = typer.Option(
        "FIN_MASTER_KEY_NEW",
        "--new-env",
        help="Environment variable holding the new key (default FIN_MASTER_KEY_NEW).",
    ),
) -> None:
    """Re-encrypt every stored AI provider key with a new master key."""

    settings = get_settings()
    try:
        result = asyncio.run(rotate_master_key_from_env(settings, old_env=old_env, new_env=new_env))
    except AppError as exc:
        typer.echo(f"Error: {exc.message}", err=True)
        raise typer.Exit(exc.exit_code) from exc
    typer.echo(
        f"Rotated {result.rotated} provider secret(s); skipped {result.skipped} without a secret."
    )


@app.command()
def seed(
    email: str = typer.Option("demo@example.com"),
    password: str = typer.Option("demo-password-123"),
) -> None:
    """Create deterministic demo data. Safe to run twice."""

    settings = get_settings()
    created = asyncio.run(seed_demo_data(settings, email=email, password=password))
    if created:
        typer.echo(f"seeded demo data for {email}")
    else:
        typer.echo(f"demo data already present for {email}")


if __name__ == "__main__":
    app()
