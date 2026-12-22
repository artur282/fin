"""FastAPI application factory."""

from __future__ import annotations

from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, Response
from fastapi.middleware.cors import CORSMiddleware
from py_core.ids import uuid7
from py_core.logging import configure_logging

from fin_api import __version__
from fin_api.config import Settings, get_settings
from fin_api.db import Database
from fin_api.errors import install_error_handlers
from fin_api.mailer import Mailer, build_mailer
from fin_api.ratelimit import RateLimiter
from fin_api.routes import (
    accounts,
    ai,
    anomalies,
    auth,
    budgets,
    categories,
    data,
    framework,
    fx_rates,
    goals,
    health,
    imports,
    investments,
    planning,
    reminders,
    reports,
    subscriptions,
    sync,
    transactions,
    transfers,
)


def create_app(
    settings: Settings | None = None,
    database: Database | None = None,
    mailer: Mailer | None = None,
) -> FastAPI:
    resolved = settings or get_settings()
    configure_logging(resolved.log_level)

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        yield
        await app.state.db.dispose()

    app = FastAPI(
        title="Fin API",
        version=__version__,
        lifespan=lifespan,
        docs_url="/docs" if resolved.docs_enabled else None,
        redoc_url=None,
        openapi_url="/openapi.json" if resolved.docs_enabled else None,
    )
    app.state.settings = resolved
    app.state.db = database or Database(resolved.database_url)
    app.state.mailer = mailer if mailer is not None else build_mailer(resolved)
    app.state.rate_limiter = RateLimiter()

    app.add_middleware(
        CORSMiddleware,
        allow_origins=resolved.cors_origins,
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
        expose_headers=["X-Request-ID"],
    )
    install_error_handlers(app)

    @app.middleware("http")
    async def _request_id(
        request: Request, call_next: Callable[[Request], Awaitable[Response]]
    ) -> Response:
        request_id = str(uuid7())
        request.state.request_id = request_id
        response = await call_next(request)
        response.headers["X-Request-ID"] = request_id
        return response

    app.include_router(health.router)
    app.include_router(auth.router, prefix="/v1")
    app.include_router(data.router, prefix="/v1")
    app.include_router(accounts.router, prefix="/v1")
    app.include_router(categories.router, prefix="/v1")
    app.include_router(transactions.router, prefix="/v1")
    app.include_router(sync.router, prefix="/v1")
    app.include_router(subscriptions.router, prefix="/v1")
    app.include_router(budgets.router, prefix="/v1")
    app.include_router(goals.router, prefix="/v1")
    app.include_router(fx_rates.router, prefix="/v1")
    app.include_router(reports.router, prefix="/v1")
    app.include_router(imports.router, prefix="/v1")
    app.include_router(ai.router, prefix="/v1")
    app.include_router(anomalies.router, prefix="/v1")
    app.include_router(transfers.router, prefix="/v1")
    app.include_router(planning.router, prefix="/v1")
    app.include_router(reminders.router, prefix="/v1")
    app.include_router(investments.router, prefix="/v1")
    app.include_router(framework.router, prefix="/v1")
    return app


app = create_app()
