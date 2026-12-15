"""Shared FastAPI dependencies: settings, sessions, authenticated principal."""

from __future__ import annotations

from dataclasses import dataclass
from uuid import UUID

from fastapi import Depends, Header, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from py_core.errors import AppError, ErrorCode
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.db import get_session
from fin_api.mailer import Mailer
from fin_api.models import Device, User
from fin_api.security import decode_access_token

_bearer = HTTPBearer(auto_error=False)


@dataclass(frozen=True)
class Principal:
    user_id: UUID
    device_id: UUID


def get_app_settings(request: Request) -> Settings:
    settings: Settings = request.app.state.settings
    return settings


def get_mailer(request: Request) -> Mailer:
    mailer: Mailer = request.app.state.mailer
    return mailer


async def get_principal(
    credentials: HTTPAuthorizationCredentials | None = Depends(_bearer),
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
) -> Principal:
    if credentials is None or not credentials.credentials:
        raise AppError(ErrorCode.UNAUTHORIZED, "missing bearer token")
    claims = decode_access_token(settings, credentials.credentials)
    device = await session.get(Device, claims.device_id)
    if device is None or device.revoked_at is not None or device.user_id != claims.user_id:
        raise AppError(ErrorCode.UNAUTHORIZED, "device is revoked or unknown")
    return Principal(user_id=claims.user_id, device_id=claims.device_id)


async def get_current_user(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> User:
    user = await session.get(User, principal.user_id)
    if user is None or user.deleted_at is not None:
        raise AppError(ErrorCode.UNAUTHORIZED, "user is not available")
    return user


async def idempotency_key(
    value: str | None = Header(default=None, alias="Idempotency-Key"),
) -> UUID | None:
    """Map the Idempotency-Key header to a sync mutation id."""

    if value is None or not value.strip():
        return None
    try:
        return UUID(value.strip())
    except ValueError as exc:
        raise AppError(ErrorCode.INVALID_INPUT, "Idempotency-Key must be a UUID") from exc
