"""Shared test fixtures: one PostgreSQL test database per session."""

from __future__ import annotations

import os
from collections.abc import AsyncIterator, Callable
from typing import Any

import httpx
import pytest
from fastapi import FastAPI
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncEngine, create_async_engine
from sqlalchemy.pool import NullPool

from fin_api.config import Settings
from fin_api.db import Database
from fin_api.main import create_app
from fin_api.models import Base

TEST_DATABASE_URL = os.environ.get(
    "FIN_TEST_DATABASE_URL",
    "postgresql+asyncpg://fin:fin@127.0.0.1:55432/fin_test",
)

_TRUNCATE = (
    "TRUNCATE TABLE changes, imports, goals, budgets, subscriptions, ai_usage, ai_providers, "
    "category_rules, "
    "fx_rates, transactions, categories, accounts, auth_tokens, refresh_tokens, devices, users "
    "RESTART IDENTITY CASCADE"
)


def make_settings(**overrides: Any) -> Settings:
    values: dict[str, Any] = {
        "database_url": TEST_DATABASE_URL,
        "jwt_secret": "test-secret-value-that-is-long-enough-32",
        "environment": "test",
        "single_user": False,
        "cors_origins": [],
    }
    values.update(overrides)
    return Settings(**values)


@pytest.fixture(scope="session")
async def engine() -> AsyncIterator[AsyncEngine]:
    engine = create_async_engine(TEST_DATABASE_URL, poolclass=NullPool)
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.drop_all)
        await connection.run_sync(Base.metadata.create_all)
    yield engine
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.drop_all)
    await engine.dispose()


@pytest.fixture
async def db(engine: AsyncEngine) -> AsyncEngine:
    async with engine.begin() as connection:
        await connection.execute(text(_TRUNCATE))
    return engine


@pytest.fixture
def make_app(db: AsyncEngine) -> Callable[..., FastAPI]:
    def _make(*, mailer: Any = None, **overrides: Any) -> FastAPI:
        return create_app(
            make_settings(**overrides),
            database=Database(TEST_DATABASE_URL, engine=db),
            mailer=mailer,
        )

    return _make


@pytest.fixture
def app(make_app: Callable[..., FastAPI]) -> FastAPI:
    return make_app()


@pytest.fixture
async def client(app: FastAPI) -> AsyncIterator[httpx.AsyncClient]:
    transport = httpx.ASGITransport(app=app, raise_app_exceptions=False)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as http_client:
        yield http_client
