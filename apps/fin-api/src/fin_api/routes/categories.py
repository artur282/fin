"""Categories routes: hierarchical categories with delete protection."""

from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, Query, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.db import get_session
from fin_api.deps import Principal, get_principal, idempotency_key
from fin_api.entities import category_payload
from fin_api.models import Category, Transaction
from fin_api.mutations import apply_mutation
from fin_api.schemas import CategoryCreate, CategoryKind, CategoryOut, CategoryUpdate

router = APIRouter(tags=["categories"])


async def _load_category(
    session: AsyncSession, principal: Principal, category_id: UUID
) -> Category:
    category = await session.get(Category, category_id)
    if category is None or category.user_id != principal.user_id or category.deleted_at is not None:
        raise AppError(
            ErrorCode.NOT_FOUND,
            "category not found",
            details={"category_id": str(category_id)},
        )
    return category


async def _category_in_use(session: AsyncSession, category_id: UUID) -> bool:
    child_count = await session.scalar(
        select(func.count())
        .select_from(Category)
        .where(Category.parent_id == category_id, Category.deleted_at.is_(None))
    )
    if child_count:
        return True
    transaction_count = await session.scalar(
        select(func.count())
        .select_from(Transaction)
        .where(Transaction.category_id == category_id, Transaction.deleted_at.is_(None))
    )
    return bool(transaction_count)


@router.get("/categories", response_model=list[CategoryOut])
async def list_categories(
    kind: CategoryKind | None = Query(default=None),
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[CategoryOut]:
    statement = select(Category).where(
        Category.user_id == principal.user_id, Category.deleted_at.is_(None)
    )
    if kind is not None:
        statement = statement.where(Category.kind == kind)
    rows = (await session.scalars(statement.order_by(Category.name.asc(), Category.id.asc()))).all()
    return [CategoryOut.model_validate(category_payload(row)) for row in rows]


@router.post("/categories", response_model=CategoryOut, status_code=status.HTTP_201_CREATED)
async def create_category(
    request: CategoryCreate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> CategoryOut:
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="category",
        entity_id=uuid7(),
        op="create",
        base_version=0,
        payload=request.model_dump(mode="json"),
        mutation_id=mutation_id,
    )
    await session.commit()
    return CategoryOut.model_validate(outcome.payload)


@router.get("/categories/{category_id}", response_model=CategoryOut)
async def get_category(
    category_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> CategoryOut:
    category = await _load_category(session, principal, category_id)
    return CategoryOut.model_validate(category_payload(category))


@router.patch("/categories/{category_id}", response_model=CategoryOut)
async def update_category(
    category_id: UUID,
    request: CategoryUpdate,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> CategoryOut:
    category = await _load_category(session, principal, category_id)
    outcome = await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="category",
        entity_id=category.id,
        op="update",
        base_version=category.version,
        payload=request.model_dump(mode="json", exclude_unset=True),
        mutation_id=mutation_id,
    )
    await session.commit()
    return CategoryOut.model_validate(outcome.payload)


@router.delete("/categories/{category_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_category(
    category_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
    mutation_id: UUID | None = Depends(idempotency_key),
) -> Response:
    category = await _load_category(session, principal, category_id)
    if await _category_in_use(session, category.id):
        raise AppError(
            ErrorCode.CONFLICT,
            "category is in use",
            details={"reason": "category_in_use", "category_id": str(category.id)},
        )
    await apply_mutation(
        session,
        user_id=principal.user_id,
        entity_name="category",
        entity_id=category.id,
        op="delete",
        base_version=category.version,
        payload={},
        mutation_id=mutation_id,
    )
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
