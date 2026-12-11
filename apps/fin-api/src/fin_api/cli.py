"""Command line entrypoint: serve, migrate and seed the Fin API."""

from __future__ import annotations

import asyncio
from pathlib import Path

import typer
import uvicorn
from alembic import command
from alembic.config import Config

from fin_api.config import Settings, get_settings
from fin_api.seed import seed_demo_data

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
