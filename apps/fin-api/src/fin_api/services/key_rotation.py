"""Master-key rotation for encrypted AI provider keys."""

from __future__ import annotations

import os
from dataclasses import dataclass

from py_core.errors import AppError, ErrorCode
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.crypto import decode_master_key, decrypt_secret, encrypt_secret
from fin_api.db import Database
from fin_api.models import AIProvider


@dataclass(frozen=True)
class RotationResult:
    rotated: int
    skipped: int


async def rotate_master_key(
    session: AsyncSession,
    *,
    old_key: bytes,
    new_key: bytes,
) -> RotationResult:
    """Re-encrypt every stored secret with the new key in one transaction."""

    rotated = 0
    skipped = 0
    try:
        rows = list(
            await session.scalars(select(AIProvider).order_by(AIProvider.id).with_for_update())
        )
        for row in rows:
            if row.secret is None:
                skipped += 1
                continue
            aad = f"{row.user_id}|{row.provider}"
            plaintext = decrypt_secret(old_key, row.secret, aad)
            blob = encrypt_secret(new_key, plaintext, aad)
            if decrypt_secret(new_key, blob, aad) != plaintext:
                raise AppError(
                    ErrorCode.INTERNAL_ERROR,
                    "master key rotation verification failed",
                )
            row.secret = blob
            rotated += 1
        await session.flush()
        await session.commit()
    except Exception:
        await session.rollback()
        raise
    return RotationResult(rotated=rotated, skipped=skipped)


async def rotate_master_key_from_env(
    settings: Settings,
    *,
    old_env: str = "FIN_MASTER_KEY",
    new_env: str = "FIN_MASTER_KEY_NEW",
) -> RotationResult:
    """Read both keys from environment variables, validate them, then rotate."""

    old_key = decode_master_key(os.environ.get(old_env), env_name=old_env)
    new_key = decode_master_key(os.environ.get(new_env), env_name=new_env)
    database = Database(settings.database_url)
    try:
        async with database.session_factory() as session:
            return await rotate_master_key(session, old_key=old_key, new_key=new_key)
    finally:
        await database.dispose()
