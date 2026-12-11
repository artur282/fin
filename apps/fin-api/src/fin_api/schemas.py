"""Request and response models for the public API contract."""

from __future__ import annotations

from datetime import date as DateOnly
from datetime import datetime
from typing import Any, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, EmailStr, Field, field_validator

AccountType = Literal["checking", "savings", "cash", "credit_card", "loan", "other"]
CategoryKind = Literal["income", "expense", "transfer"]
EntityName = Literal["account", "category", "transaction"]
MutationOp = Literal["create", "update", "delete"]


def normalize_currency(value: str) -> str:
    normalized = value.strip().upper()
    if len(normalized) != 3 or not normalized.isalpha():
        raise ValueError("currency must be a three-letter ISO-4217 code")
    return normalized


class APIModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


# --- auth -----------------------------------------------------------------


class RegisterRequest(APIModel):
    email: EmailStr
    password: str = Field(min_length=8, max_length=128)
    base_currency: str = "EUR"

    _normalize_currency = field_validator("base_currency")(normalize_currency)


class LoginRequest(APIModel):
    email: EmailStr
    password: str = Field(min_length=1, max_length=128)
    device_name: str = Field(default="Unknown device", max_length=120)
    platform: str = Field(default="other", max_length=32)


class RefreshRequest(APIModel):
    refresh_token: str | None = Field(default=None, min_length=16, max_length=512)


class TokenPair(BaseModel):
    access_token: str
    refresh_token: str
    token_type: str = "bearer"
    expires_in: int


class UserOut(BaseModel):
    id: UUID
    email: str
    base_currency: str
    created_at: datetime


class DeviceOut(BaseModel):
    id: UUID
    name: str
    platform: str
    created_at: datetime
    last_seen_at: datetime
    revoked_at: datetime | None = None


class AuthResponse(BaseModel):
    user: UserOut
    tokens: TokenPair


# --- accounts -------------------------------------------------------------


class AccountCreate(APIModel):
    name: str = Field(min_length=1, max_length=120)
    type: AccountType
    currency: str
    institution: str | None = Field(default=None, max_length=120)
    opening_balance_minor: int = 0

    _normalize_currency = field_validator("currency")(normalize_currency)


class AccountUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    type: AccountType | None = None
    currency: str | None = None
    institution: str | None = Field(default=None, max_length=120)
    opening_balance_minor: int | None = None
    archived: bool | None = None

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None


class AccountOut(BaseModel):
    id: UUID
    name: str
    type: str
    currency: str
    institution: str | None
    opening_balance_minor: int
    archived_at: datetime | None
    version: int
    created_at: datetime
    updated_at: datetime


# --- categories -----------------------------------------------------------


class CategoryCreate(APIModel):
    name: str = Field(min_length=1, max_length=80)
    kind: CategoryKind = "expense"
    parent_id: UUID | None = None
    color: str | None = Field(default=None, max_length=20)


class CategoryUpdate(APIModel):
    name: str | None = Field(default=None, min_length=1, max_length=80)
    kind: CategoryKind | None = None
    parent_id: UUID | None = None
    color: str | None = Field(default=None, max_length=20)


class CategoryOut(BaseModel):
    id: UUID
    parent_id: UUID | None
    name: str
    kind: str
    color: str | None
    version: int
    created_at: datetime
    updated_at: datetime


# --- transactions ---------------------------------------------------------


class TransactionCreate(APIModel):
    account_id: UUID
    date: DateOnly
    amount_minor: int
    currency: str
    counterparty: str | None = Field(default=None, max_length=160)
    description: str | None = None
    category_id: UUID | None = None
    notes: str | None = None
    source: str = Field(default="manual", max_length=20)
    external_id: str | None = Field(default=None, max_length=160)

    _normalize_currency = field_validator("currency")(normalize_currency)

    @field_validator("amount_minor")
    @classmethod
    def _nonzero(cls, value: int) -> int:
        if value == 0:
            raise ValueError("amount_minor must not be zero")
        return value


class TransactionUpdate(APIModel):
    account_id: UUID | None = None
    date: DateOnly | None = None
    amount_minor: int | None = None
    currency: str | None = None
    counterparty: str | None = Field(default=None, max_length=160)
    description: str | None = None
    category_id: UUID | None = None
    notes: str | None = None
    external_id: str | None = Field(default=None, max_length=160)

    @field_validator("currency")
    @classmethod
    def _normalize_optional_currency(cls, value: str | None) -> str | None:
        return normalize_currency(value) if value is not None else None

    @field_validator("amount_minor")
    @classmethod
    def _nonzero(cls, value: int | None) -> int | None:
        if value == 0:
            raise ValueError("amount_minor must not be zero")
        return value


class TransactionOut(BaseModel):
    id: UUID
    account_id: UUID
    date: DateOnly
    amount_minor: int
    currency: str
    counterparty: str | None
    description: str | None
    category_id: UUID | None
    notes: str | None
    source: str
    external_id: str | None
    version: int
    created_at: datetime
    updated_at: datetime


class TransactionPage(BaseModel):
    items: list[TransactionOut]
    next_cursor: str | None = None


class BulkCategorizeRequest(APIModel):
    transaction_ids: list[UUID] = Field(min_length=1, max_length=500)
    category_id: UUID | None = None


# --- sync -----------------------------------------------------------------


class Mutation(APIModel):
    mutation_id: UUID
    client_id: UUID | None = None
    entity: EntityName
    entity_id: UUID
    op: MutationOp
    base_version: int = Field(ge=0)
    payload: dict[str, Any] = Field(default_factory=dict)


class PushRequest(APIModel):
    device_id: UUID | None = None
    mutations: list[Mutation] = Field(min_length=1, max_length=100)


class AppliedMutation(BaseModel):
    mutation_id: UUID
    entity_id: UUID
    version: int
    seq: int | None = None
    duplicate: bool = False


class ConflictItem(BaseModel):
    mutation_id: UUID
    entity: str
    entity_id: UUID
    server_version: int | None = None
    server_payload: dict[str, Any] | None = None
    reason: str


class PushResponse(BaseModel):
    applied: list[AppliedMutation]
    conflicts: list[ConflictItem]
    next_seq: int


class ChangeOut(BaseModel):
    seq: int
    entity: str
    entity_id: UUID
    op: str
    version: int
    payload: dict[str, Any]
    deleted_at: datetime | None = None


class PullResponse(BaseModel):
    changes: list[ChangeOut]
    next_seq: int
    has_more: bool


class BootstrapResponse(BaseModel):
    accounts: list[AccountOut]
    categories: list[CategoryOut]
    transactions: list[TransactionOut]
    last_seq: int
