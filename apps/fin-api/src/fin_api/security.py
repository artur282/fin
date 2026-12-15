"""Password hashing, JWT access tokens and refresh-token helpers."""

from __future__ import annotations

import hashlib
import secrets
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from uuid import UUID

import jwt
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError, VerifyMismatchError
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7

from fin_api.config import Settings

_hasher = PasswordHasher()


def hash_password(password: str) -> str:
    return _hasher.hash(password)


def verify_password(password_hash: str, password: str) -> bool:
    try:
        return _hasher.verify(password_hash, password)
    except (VerifyMismatchError, VerificationError, InvalidHashError):
        return False


def password_needs_rehash(password_hash: str) -> bool:
    try:
        return _hasher.check_needs_rehash(password_hash)
    except InvalidHashError:
        return True


@dataclass(frozen=True)
class AccessClaims:
    user_id: UUID
    device_id: UUID


def create_access_token(settings: Settings, user_id: UUID, device_id: UUID) -> tuple[str, int]:
    expires_in = settings.access_token_minutes * 60
    now = datetime.now(UTC)
    payload = {
        "sub": str(user_id),
        "did": str(device_id),
        "typ": "access",
        "iat": int(now.timestamp()),
        "exp": int((now + timedelta(seconds=expires_in)).timestamp()),
        "jti": str(uuid7()),
    }
    token = jwt.encode(payload, settings.jwt_secret, algorithm=settings.jwt_algorithm)
    return token, expires_in


def decode_access_token(settings: Settings, token: str) -> AccessClaims:
    try:
        payload = jwt.decode(
            token,
            settings.jwt_secret,
            algorithms=[settings.jwt_algorithm],
            options={"require": ["exp", "sub", "did"]},
        )
        if payload.get("typ") != "access":
            raise AppError(ErrorCode.UNAUTHORIZED, "invalid token type")
        return AccessClaims(user_id=UUID(str(payload["sub"])), device_id=UUID(str(payload["did"])))
    except AppError:
        raise
    except (jwt.InvalidTokenError, ValueError, KeyError) as exc:
        raise AppError(ErrorCode.UNAUTHORIZED, "invalid or expired token") from exc


def generate_refresh_token() -> str:
    return secrets.token_urlsafe(48)


def generate_token() -> str:
    return secrets.token_urlsafe(32)


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def hash_refresh_token(token: str) -> str:
    return hash_token(token)


def refresh_token_expiry(settings: Settings) -> datetime:
    return datetime.now(UTC) + timedelta(days=settings.refresh_token_days)


def auth_token_expiry(minutes: int) -> datetime:
    return datetime.now(UTC) + timedelta(minutes=minutes)
