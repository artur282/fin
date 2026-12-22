"""The single write path: apply a mutation, bump the version, append to the change log."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any
from uuid import UUID

from py_core.errors import AppError, ErrorCode
from sqlalchemy import func, select, text
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.entities import EntitySpec, spec_for, validated_payload
from fin_api.models import Account, Change, Transaction

# Transaction-level advisory lock keyed by the user: hashtext collisions only add
# serialization, never share data. Released at commit/rollback.
_LOCK_USER_CHANGES = text("SELECT pg_advisory_xact_lock(hashtext(:user_key))")


@dataclass(frozen=True)
class ApplyOutcome:
    entity: str
    entity_id: UUID
    version: int
    seq: int | None
    payload: dict[str, Any]
    duplicate: bool = False


def _integrity_reason(exc: IntegrityError) -> str:
    # asyncpg reports no constraint_name for a unique index; the driver message has it.
    message = str(getattr(exc, "orig", exc))
    if "ux_transactions_account_external" in message:
        return "duplicate_external_id"
    if "ux_fx_rates_user_pair_date" in message:
        return "duplicate_fx_rate"
    if "ux_changes_user_mutation" in message:
        return "duplicate_mutation"
    return "integrity_violation"


async def _flush(session: AsyncSession) -> None:
    """Surface database constraint violations as typed conflicts, never 500s."""

    try:
        await session.flush()
    except IntegrityError as exc:
        raise AppError(
            ErrorCode.CONFLICT,
            "conflict with an existing row",
            details={"reason": _integrity_reason(exc)},
        ) from exc


def _conflict(spec: EntitySpec, row: Any, reason: str) -> AppError:
    return AppError(
        ErrorCode.CONFLICT,
        "version conflict",
        details={
            "entity": spec.name,
            "entity_id": str(row.id),
            "server_version": row.version,
            "server_payload": spec.serialize(row),
            "reason": reason,
        },
    )


async def _lock_user_changes(session: AsyncSession, user_id: UUID) -> None:
    """Serialize this user's change-log inserts for the rest of the transaction.

    ``changes.seq`` is allocated at insert time, so without serialization a lower
    seq could commit after a higher one and a pull cursor advanced to the higher
    value would skip it forever. The lock makes seq order equal commit order; it is
    released on commit/rollback, so a failed push savepoint frees it for the next
    mutation while a successful one keeps it until the batch commits.
    """

    await session.execute(_LOCK_USER_CHANGES, {"user_key": str(user_id)})


async def _find_existing_mutation(
    session: AsyncSession, user_id: UUID, mutation_id: UUID | None
) -> Change | None:
    if mutation_id is None:
        return None
    return await session.scalar(
        select(Change).where(Change.user_id == user_id, Change.mutation_id == mutation_id)
    )


async def apply_mutation(
    session: AsyncSession,
    *,
    user_id: UUID,
    entity_name: str,
    entity_id: UUID,
    op: str,
    base_version: int,
    payload: dict[str, Any],
    client_id: UUID | None = None,
    mutation_id: UUID | None = None,
) -> ApplyOutcome:
    """Apply one create/update/delete. The caller owns the transaction boundary."""

    spec = spec_for(entity_name)

    if op not in ("create", "update", "delete"):
        raise AppError(
            ErrorCode.INVALID_INPUT,
            f"unsupported operation: {op}",
            details={"op": op},
        )

    existing_change = await _find_existing_mutation(session, user_id, mutation_id)
    if existing_change is not None:
        return ApplyOutcome(
            entity=existing_change.entity,
            entity_id=existing_change.entity_id,
            version=existing_change.version,
            seq=existing_change.seq,
            payload=existing_change.payload,
            duplicate=True,
        )

    # A replay needs no new change, so only new writes take the lock.
    await _lock_user_changes(session, user_id)

    if op == "create":
        if base_version != 0:
            raise AppError(
                ErrorCode.CONFLICT,
                "create requires base_version 0",
                details={"reason": "invalid_base_version", "base_version": base_version},
            )
        current = await session.get(spec.model, entity_id)
        if current is not None:
            if current.user_id != user_id:
                # A colliding id owned by another user must not disclose that row.
                raise AppError(
                    ErrorCode.CONFLICT,
                    "entity already exists",
                    details={
                        "reason": "entity_exists",
                        "entity": spec.name,
                        "entity_id": str(entity_id),
                    },
                )
            raise AppError(
                ErrorCode.CONFLICT,
                "entity already exists",
                details={
                    "reason": "entity_exists",
                    "entity": spec.name,
                    "entity_id": str(entity_id),
                    "server_version": current.version,
                    "server_payload": spec.serialize(current),
                },
            )
        data = validated_payload(spec, payload, partial=False)
        data = await spec.prepare(session, user_id, data, None)
        row = spec.model(id=entity_id, user_id=user_id, version=1, **data)
        session.add(row)
        await _flush(session)
    else:
        row = await session.scalar(
            select(spec.model).where(spec.model.id == entity_id).with_for_update()
        )
        if row is None or row.user_id != user_id or row.deleted_at is not None:
            raise AppError(
                ErrorCode.NOT_FOUND,
                f"{spec.name} not found",
                details={"entity": spec.name, "entity_id": str(entity_id)},
            )
        if row.version != base_version:
            raise _conflict(spec, row, "stale_base_version")
        if op == "update":
            data = validated_payload(spec, payload, partial=True)
            data = await spec.prepare(session, user_id, data, row)
            for key, value in data.items():
                setattr(row, key, value)
            row.version = row.version + 1
            await _flush(session)
        else:
            if isinstance(row, Account):
                live_transactions = await session.scalar(
                    select(func.count())
                    .select_from(Transaction)
                    .where(
                        Transaction.account_id == row.id,
                        Transaction.deleted_at.is_(None),
                    )
                )
                if live_transactions:
                    raise AppError(
                        ErrorCode.INVALID_INPUT,
                        "cannot delete an account that has transactions; archive it instead",
                        details={
                            "reason": "account_has_transactions",
                            "account_id": str(row.id),
                        },
                    )
            row.deleted_at = datetime.now(UTC)
            row.version = row.version + 1
            await _flush(session)

    await session.refresh(row)
    canonical = spec.serialize(row)
    change = Change(
        user_id=user_id,
        entity=spec.name,
        entity_id=row.id,
        op=op,
        version=row.version,
        payload=canonical,
        client_id=client_id,
        mutation_id=mutation_id,
    )
    session.add(change)
    await _flush(session)
    return ApplyOutcome(
        entity=spec.name,
        entity_id=row.id,
        version=row.version,
        seq=change.seq,
        payload=canonical,
    )
